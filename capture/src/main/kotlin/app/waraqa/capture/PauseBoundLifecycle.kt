package app.waraqa.capture

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry

/**
 * CameraX keeps the camera open until ON_STOP. This owner reports "stopped" from ON_PAUSE instead, so
 * the camera is released the moment the screen loses focus, while the bound use cases stay configured
 * and the next resume only has to reopen the device.
 */
internal class PauseBoundLifecycleOwner(private val host: LifecycleOwner) : LifecycleOwner {
    private val registry = LifecycleRegistry(this)
    override val lifecycle: Lifecycle get() = registry

    private val observer = LifecycleEventObserver { _, event ->
        when (event) {
            Lifecycle.Event.ON_RESUME -> registry.currentState = Lifecycle.State.RESUMED
            Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> registry.currentState = Lifecycle.State.CREATED
            Lifecycle.Event.ON_CREATE, Lifecycle.Event.ON_START -> {
                if (registry.currentState == Lifecycle.State.INITIALIZED) {
                    registry.currentState = Lifecycle.State.CREATED
                }
            }
            Lifecycle.Event.ON_DESTROY -> registry.currentState = Lifecycle.State.DESTROYED
            Lifecycle.Event.ON_ANY -> Unit
        }
    }

    init {
        host.lifecycle.addObserver(observer)
    }

    fun release() {
        host.lifecycle.removeObserver(observer)
        if (registry.currentState != Lifecycle.State.INITIALIZED) {
            registry.currentState = Lifecycle.State.DESTROYED
        }
    }
}
