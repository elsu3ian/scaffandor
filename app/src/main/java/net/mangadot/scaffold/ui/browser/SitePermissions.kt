package net.mangadot.scaffold.ui.browser

import android.Manifest
import android.content.pm.PackageManager
import android.os.SystemClock
import android.webkit.GeolocationPermissions
import android.webkit.PermissionRequest
import androidx.activity.ComponentActivity
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import net.mangadot.scaffold.ui.container.PagePermissions
import net.mangadot.scaffold.ui.theme.showCosmic

/**
 * A site in the browser asking for the camera, the microphone or the location. Someone is asked every
 * time, and nothing is remembered but a no, which holds until the page is left, so a site can't keep
 * asking. Create it while the screen is being created.
 */
class SitePermissions(private val activity: ComponentActivity) {

    // Android's own question comes after this one, where the app itself hasn't been allowed yet
    private val android = PagePermissions(activity)
    private val refused = mutableSetOf<Question>()
    private var dialog: AlertDialog? = null
    private var asking: PermissionRequest? = null

    // The web engine asks for the location again once Android's own question closes, and shouldn't be
    // the reason someone answers twice
    private var justAllowed: Question? = null
    private var allowedAt = 0L

    /** [onScreen] is false for a page that can't be seen, which can't ask. */
    fun location(origin: String, callback: GeolocationPermissions.Callback, onScreen: Boolean) {
        val question = Question(PageText.site(origin), "location")
        if (onScreen && question == justAllowed && SystemClock.elapsedRealtime() - allowedAt < ASKED_AGAIN_MS) {
            justAllowed = null
            return android.requestLocation(origin, callback)
        }
        if (!onScreen || !mayAsk(question)) return callback.invoke(origin, false, false)
        ask(question) { allowed ->
            if (!allowed) return@ask callback.invoke(origin, false, false)
            val asksAndroid = ContextCompat.checkSelfPermission(activity, Manifest.permission.ACCESS_COARSE_LOCATION) !=
                PackageManager.PERMISSION_GRANTED
            android.requestLocation(origin) { site, granted, retain ->
                if (granted && asksAndroid) {
                    justAllowed = question
                    allowedAt = SystemClock.elapsedRealtime()
                }
                callback.invoke(site, granted, retain)
            }
        }
    }

    fun media(request: PermissionRequest, onScreen: Boolean) {
        val wanted = request.resources.filter { it in NAMES }
        val question = Question(PageText.site(request.origin.toString()), wanted.map(NAMES::getValue).sorted().joinToString(" and "))
        if (wanted.isEmpty() || !onScreen || !mayAsk(question)) return request.deny()
        asking = request
        ask(question) { allowed ->
            // Withdrawn by the page meanwhile, so there's nothing left to answer
            if (asking !== request) return@ask
            asking = null
            if (allowed) android.requestMedia(request, wanted) else request.deny()
        }
    }

    /** The page gave up waiting. */
    fun withdrawn(request: PermissionRequest) {
        if (asking !== request) return
        asking = null
        dialog?.dismiss()
    }

    /** Another page may ask again. */
    fun leftPage() {
        dialog?.dismiss()
        refused.clear()
        justAllowed = null
    }

    private data class Question(val site: String, val thing: String)

    // One question at a time, or a page could stack them up. A page that plays on in the background
    // can't ask at all: only someone looking at it can say yes.
    private fun mayAsk(question: Question) =
        question.site.isNotEmpty() && dialog == null && question !in refused && !activity.isFinishing &&
            activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)

    private fun ask(question: Question, answer: (Boolean) -> Unit) {
        var allowed = false
        dialog = AlertDialog.Builder(activity)
            .setTitle("Allow ${question.thing}?")
            .setMessage("${question.site} wants to use your ${question.thing}.")
            .setNegativeButton("Block", null)
            .setPositiveButton("Allow") { _, _ -> allowed = true }
            .setOnDismissListener {
                dialog = null
                if (!allowed) refused += question
                answer(allowed)
            }
            .showCosmic()
    }

    private companion object {
        const val ASKED_AGAIN_MS = 2000L

        val NAMES = mapOf(
            PermissionRequest.RESOURCE_VIDEO_CAPTURE to "camera",
            PermissionRequest.RESOURCE_AUDIO_CAPTURE to "microphone"
        )
    }
}
