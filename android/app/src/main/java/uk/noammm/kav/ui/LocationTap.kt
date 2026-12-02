package uk.noammm.kav.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.ActivityCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import uk.noammm.kav.LOCATION_PERMISSIONS
import uk.noammm.kav.Prefs
import uk.noammm.kav.hasLocationPermission

// A rider's tap on a Use my location control. It asks Android; once the rider has refused the prompt twice, Android
// answers no at once without showing it, and the tap would do nothing: then Kav's own page in the phone's settings
// opens, where the location can be allowed, and coming back with it allowed carries on as a yes in the prompt would.
@Composable
internal fun rememberLocationTap(onAllowed: () -> Unit, onRefused: () -> Unit = {}): () -> Unit {
    val ctx = LocalContext.current
    val allowed by rememberUpdatedState(onAllowed)
    val refused by rememberUpdatedState(onRefused)
    val before = remember { booleanArrayOf(false) }
    var inSettings by rememberSaveable { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        when {
            granted.values.any { it } -> allowed()
            LocationTap.unshown(Prefs.locationRefused(ctx) == true, before[0], LocationTap.rationale(ctx)) -> {
                inSettings = runCatching {
                    ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", ctx.packageName, null)))
                }.isSuccess
                if (!inSettings) refused()
            }
            else -> refused()
        }
    }
    // Back from the settings page, which hid Kav (the prompt only pauses it, and its answer comes before Kav resumes).
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val back = LifecycleEventObserver { _, event ->
            if (event != Lifecycle.Event.ON_START || !inSettings) return@LifecycleEventObserver
            inSettings = false
            if (hasLocationPermission(ctx)) allowed() else refused()
        }
        lifecycle.addObserver(back)
        onDispose { lifecycle.removeObserver(back) }
    }
    return {
        before[0] = LocationTap.rationale(ctx)
        launcher.launch(LOCATION_PERMISSIONS)
    }
}

internal object LocationTap {
    // Android asks an app to explain why it wants a permission (shouldShowRequestPermissionRationale) only between the
    // rider's first refusal of its prompt and the second; after the second it shows the prompt no more. Kav notes the
    // first, and forgets it once it has the location, as allowing it lets Android show the prompt again.
    fun note(activity: Activity) {
        val noted = Prefs.locationRefused(activity)
        val now = refusedNext(noted, Prefs.onboarded(activity), hasLocationPermission(activity), rationale(activity))
        if (now != noted) Prefs.setLocationRefused(activity, now)
    }

    // Before Kav first noted (noted is null), a Kav set up without the location has met the prompt already, at setup's
    // first button and at each opening, and may have refused it twice unnoted: it counts as refused. A new install is
    // first noted while its setup is still showing.
    fun refusedNext(noted: Boolean?, onboarded: Boolean, allowed: Boolean, rationale: Boolean): Boolean =
        !allowed && ((noted ?: onboarded) || rationale)

    // A no from Android went unshown when the rider had refused before and Android asked for no explanation either
    // before the tap or after it. A prompt dismissed without an answer also says no with none asked for, but only one
    // never refused (none asked for before it) or once refused (one asked for before it and after it).
    fun unshown(refused: Boolean, rationaleBefore: Boolean, rationaleAfter: Boolean): Boolean =
        refused && !rationaleBefore && !rationaleAfter

    fun rationale(ctx: Context): Boolean {
        val activity = ctx.activity() ?: return false
        return LOCATION_PERMISSIONS.any { ActivityCompat.shouldShowRequestPermissionRationale(activity, it) }
    }

    private tailrec fun Context.activity(): Activity? = when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.activity()
        else -> null
    }
}
