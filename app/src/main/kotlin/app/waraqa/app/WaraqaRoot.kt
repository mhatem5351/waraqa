package app.waraqa.app

import android.graphics.Color as AndroidColor
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.LocalActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.ui.LocalNavAnimatedContentScope
import androidx.navigation3.ui.NavDisplay
import app.waraqa.app.crop.CropScreen
import app.waraqa.app.library.ImportBanner
import app.waraqa.app.library.LibraryScreen
import app.waraqa.app.review.ReviewScreen
import app.waraqa.app.settings.ThemeMode
import app.waraqa.designsystem.Space
import app.waraqa.designsystem.WaraqaSnackbarHost
import app.waraqa.designsystem.WaraqaTheme
import app.waraqa.designsystem.paperGrain
import app.waraqa.designsystem.rememberReduceMotion

@OptIn(ExperimentalSharedTransitionApi::class)
internal val LocalSharedTransition = compositionLocalOf<SharedTransitionScope?> { null }

/** The card-to-pager morph: same key on the library's top sheet and on the page in review. */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
internal fun Modifier.documentBounds(documentId: String): Modifier {
    val shared = LocalSharedTransition.current ?: return this
    if (rememberReduceMotion()) return this
    val visibility = LocalNavAnimatedContentScope.current
    return with(shared) {
        this@documentBounds.sharedBounds(
            sharedContentState = rememberSharedContentState("document-$documentId"),
            animatedVisibilityScope = visibility,
        )
    }
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun WaraqaRoot(app: WaraqaApp) {
    val settings by app.settings.state.collectAsStateWithLifecycle()
    // Empty for a few milliseconds while preferences load: the themed window background shows
    // instead of a flash of the wrong theme.
    val loaded = settings ?: return
    val dark = when (loaded.theme) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    val backStack = rememberSaveable(saver = BackStackSaver) {
        mutableStateListOf<Route>(Route.Library)
    }
    val top = backStack.lastOrNull() ?: Route.Library
    val controller = app.controller

    SystemBars(lightIcons = dark || top is Route.Capture || top is Route.Crop)

    fun pop() {
        if (backStack.size > 1) backStack.removeAt(backStack.lastIndex)
    }

    // Screens stay tappable during transitions and saves finish late, so each move states where it
    // comes from and is dropped unless that screen is still on top. This stops double pushes and pops.
    fun go(from: Route, to: Route) {
        if (backStack.lastOrNull() == from) backStack.add(to)
    }

    fun leave(from: Route) {
        if (backStack.lastOrNull() == from) pop()
    }

    fun replace(from: Route, to: Route) {
        if (backStack.lastOrNull() == from) backStack[backStack.lastIndex] = to
    }

    WaraqaTheme(darkTheme = dark) {
        Box(
            Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .paperGrain(),
        ) {
            SharedTransitionLayout {
                CompositionLocalProvider(LocalSharedTransition provides this) {
                    val reduce = rememberReduceMotion()
                    NavDisplay(
                        backStack = backStack,
                        onBack = ::pop,
                        transitionSpec = {
                            if (reduce) {
                                fadeIn(tween(90)) togetherWith fadeOut(tween(90))
                            } else {
                                (fadeIn(tween(220, delayMillis = 40)) + slideInVertically(tween(280)) { it / 28 }) togetherWith
                                    fadeOut(tween(120))
                            }
                        },
                        popTransitionSpec = {
                            if (reduce) {
                                fadeIn(tween(90)) togetherWith fadeOut(tween(90))
                            } else {
                                fadeIn(tween(200)) togetherWith
                                    (fadeOut(tween(160)) + slideOutVertically(tween(220)) { it / 28 })
                            }
                        },
                        predictivePopTransitionSpec = {
                            fadeIn(tween(200)) togetherWith
                                (fadeOut(tween(200)) + scaleOut(tween(200), targetScale = 0.92f))
                        },
                        entryProvider = entryProvider {
                            entry<Route.Library> {
                                LibraryScreen(
                                    app = app,
                                    onScan = { go(Route.Library, Route.Capture()) },
                                    onOpenDocument = { id, page -> go(Route.Library, Route.Review(id, page)) },
                                )
                            }
                            entry<Route.Capture>(
                                // No slide: the viewfinder should simply be there, as fast as possible.
                                metadata = NavDisplay.transitionSpec {
                                    fadeIn(tween(120)) togetherWith ExitTransition.KeepUntilTransitionsFinished
                                } + NavDisplay.popTransitionSpec {
                                    EnterTransition.None togetherWith fadeOut(tween(120))
                                },
                            ) { route ->
                                CaptureHost(
                                    route = route,
                                    controller = controller,
                                    onSaved = { document ->
                                        // A new document replaces the camera, so Back from review goes to the library.
                                        if (route.documentId == null) {
                                            replace(route, Route.Review(document.id))
                                        } else {
                                            leave(route)
                                        }
                                    },
                                    onCancel = { leave(route) },
                                )
                            }
                            entry<Route.Review> { route ->
                                ReviewScreen(
                                    route = route,
                                    app = app,
                                    onBack = { leave(route) },
                                    onCrop = { pageId -> go(route, Route.Crop(route.documentId, pageId)) },
                                    onRetake = { pageId -> go(route, Route.Capture(route.documentId, pageId)) },
                                    onAddFromCamera = { go(route, Route.Capture(route.documentId)) },
                                    // Back from the new camera goes to the library, not this finished document.
                                    onNewScan = { replace(route, Route.Capture()) },
                                )
                            }
                            entry<Route.Crop> { route ->
                                CropScreen(route = route, app = app, onDone = { leave(route) })
                            }
                        },
                    )
                }
            }
            val lift by animateDpAsState(
                when (top) {
                    Route.Library -> 128.dp
                    // Above the strip, tools and Share button, so that nothing is blocked while it shows.
                    is Route.Review -> 216.dp
                    is Route.Crop -> 88.dp
                    is Route.Capture -> 120.dp
                },
                label = "snackbar-lift",
            )
            controller.importProgress?.let { progress ->
                ImportBanner(
                    progress,
                    Modifier
                        .align(Alignment.TopCenter)
                        .statusBarsPadding()
                        .padding(top = Space.sm),
                )
            }
            WaraqaSnackbarHost(
                controller.snackbar,
                Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .imePadding()
                    .padding(bottom = lift),
            )
        }
    }
}

@Composable
private fun SystemBars(lightIcons: Boolean) {
    val activity = LocalActivity.current as? ComponentActivity ?: return
    LaunchedEffect(lightIcons) {
        val transparent = AndroidColor.TRANSPARENT
        val style = if (lightIcons) SystemBarStyle.dark(transparent) else SystemBarStyle.light(transparent, transparent)
        activity.enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
    }
}
