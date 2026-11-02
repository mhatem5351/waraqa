# OCR module

On-device OCR with PP-OCRv5 mobile detector and Arabic recogniser on ONNX Runtime. Use it through `createOcrEngine(context)`.

## Runtime

`libs/jni/arm64-v8a/*.so` and `libs/onnxruntime-1.31.1.jar` are a reduced-ops ONNX Runtime v1.31.1, built from source for arm64-v8a with 16 KB page alignment.

To reproduce, from an empty directory, with NDK 28.2.13676358 and JDK 21 installed:

```sh
export ANDROID_HOME=$HOME/Library/Android/sdk
export JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home
PROJECT=/path/to/opensource-camscanner

python3.11 -m venv venv
venv/bin/pip install 'cmake>=3.31,<4' ninja flatbuffers
export PATH=$PWD/venv/bin:$JAVA_HOME/bin:$PATH
git clone --depth 1 --branch v1.31.1 https://github.com/microsoft/onnxruntime.git
OUT=$PWD/build
cd onnxruntime

# This exits with an error at its last step, which packages an AAR we do not use. On JDK 21 that step
# fails in AGP's jlink transform, and it can also wait a long time on downloads. Stop it, or let it fail,
# once libonnxruntime4j_jni.so and java/build/libs/onnxruntime.jar exist.
python3 tools/ci_build/build.py \
  --build_dir "$OUT" --config MinSizeRel --enable_lto \
  --android --android_sdk_path "$ANDROID_HOME" \
  --android_ndk_path "$ANDROID_HOME/ndk/28.2.13676358" \
  --android_abi arm64-v8a --android_api 31 \
  --cmake_generator Ninja --parallel 10 --skip_tests --skip_submodule_sync \
  --compile_no_warning_as_error --build_shared_lib --build_java \
  --disable_ml_ops --disable_rtti --minimal_build \
  --include_ops_by_config "$PROJECT/ocr/config/required_operators.config" \
  --cmake_extra_defines onnxruntime_USE_KLEIDIAI=OFF onnxruntime_BUILD_UNIT_TESTS=OFF \
  "CMAKE_SHARED_LINKER_FLAGS=-Wl,-z,max-page-size=16384"

cd "$OUT/MinSizeRel"
STRIP=$ANDROID_HOME/ndk/28.2.13676358/toolchains/llvm/prebuilt/darwin-x86_64/bin/llvm-strip
cp libonnxruntime.so libonnxruntime4j_jni.so "$PROJECT/ocr/libs/jni/arm64-v8a/"
"$STRIP" --strip-all "$PROJECT"/ocr/libs/jni/arm64-v8a/*.so
cp java/build/libs/onnxruntime.jar "$PROJECT/ocr/libs/onnxruntime-1.31.1.jar"
# The jar repeats both libraries as resources. Android loads them from jniLibs, so these would only add size.
zip -q -d "$PROJECT/ocr/libs/onnxruntime-1.31.1.jar" 'ai/onnxruntime/native/*'
```

Check alignment with `llvm-readelf -lW`: every `LOAD` segment must show `0x4000`.

Exceptions stay on, so a runtime failure reaches Kotlin as an exception. With `--disable_exceptions` the core is smaller, but any ONNX Runtime error aborts the whole process.

`-Pwaraqa.ortJni=DIR` builds the module against another set of libraries, for comparing builds.

## Tests

- `./gradlew :ocr:testDebugUnitTest` runs logic tests and the full pipeline on the JVM with desktop ONNX Runtime, on the bundled pages. `-Dwaraqa.pages=DIR` scores a directory with its own `gt.tsv` and `baseline.tsv`.
- `./gradlew :ocr:connectedDebugAndroidTest` runs on the phone. Hold the phone lock. Results are in logcat under the tag `WaraqaOcr`. Runner arguments select a configuration; see `OcrDeviceTest`.
- `src/androidTest/assets/pages/baseline.tsv` holds the spike's Python results per page from its own scoring code, so the Kotlin port is compared with them directly.
