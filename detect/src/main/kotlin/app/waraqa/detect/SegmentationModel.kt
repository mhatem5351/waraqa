package app.waraqa.detect

import android.content.res.AssetManager
import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel
import com.google.ai.edge.litert.TensorBuffer

/**
 * A document segmentation network. RGB in [-1, 1] goes in and a score per pixel comes out. Scores are
 * not probabilities: this model's run from about -17 to +17, with 0.5 as the decision point.
 */
interface SegmentationModel : AutoCloseable {
    val inputSize: Int

    /** [input] has inputSize x inputSize x 3 values. The result has inputSize x inputSize values. */
    fun run(input: FloatArray): FloatArray
}

/** FairScan's MobileNetV2 DeepLabV3+: float32 [1,256,256,3] to float32 [1,256,256,1], int8 weights. */
class LiteRtSegmentationModel(
    assets: AssetManager,
    accelerator: Accelerator = Accelerator.CPU,
    numThreads: Int = DEFAULT_THREADS,
) : SegmentationModel {
    private val model: CompiledModel = CompiledModel.create(
        assets,
        ASSET_NAME,
        CompiledModel.Options(accelerator).apply {
            if (accelerator == Accelerator.CPU) {
                cpuOptions = CompiledModel.CpuOptions(numThreads, null, null)
            }
        },
    )
    private val inputs: List<TensorBuffer> = model.createInputBuffers()
    private val outputs: List<TensorBuffer> = model.createOutputBuffers()

    override val inputSize: Int = INPUT_SIZE

    override fun run(input: FloatArray): FloatArray {
        inputs[0].writeFloat(input)
        model.run(inputs, outputs)
        return outputs[0].readFloat()
    }

    override fun close() {
        inputs.forEach { it.close() }
        outputs.forEach { it.close() }
        model.close()
    }

    companion object {
        const val ASSET_NAME = "document_segmentation.tflite"
        const val INPUT_SIZE = 256
        const val DEFAULT_THREADS = 2
    }
}
