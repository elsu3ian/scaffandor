package net.mangadot.scaffold.ui.container

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts

/** Lets a page's file upload open the phone's file picker. Create it while the screen is being created. */
class FileChooser(private val activity: ComponentActivity) {

    private var pending: ValueCallback<Array<Uri>>? = null

    private val picker = activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        pending?.onReceiveValue(extractUris(result.resultCode, result.data))
        pending = null
    }

    /** For WebChromeClient.onShowFileChooser. */
    fun choose(callback: ValueCallback<Array<Uri>>, params: WebChromeClient.FileChooserParams): Boolean {
        // A page asking again before the last choice came back gets nothing for the first
        pending?.onReceiveValue(null)
        pending = callback
        val multiple = params.mode == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE
        val intent = runCatching { params.createIntent() }.getOrNull()?.apply {
            if (multiple) putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        }
        return try {
            picker.launch(intent ?: fallbackIntent(multiple))
            true
        } catch (e: Exception) {
            try {
                picker.launch(fallbackIntent(multiple))
                true
            } catch (e2: Exception) {
                pending = null
                Toast.makeText(activity, "No app can choose files on this device", Toast.LENGTH_SHORT).show()
                false
            }
        }
    }

    private fun fallbackIntent(multiple: Boolean) = Intent(Intent.ACTION_GET_CONTENT).apply {
        addCategory(Intent.CATEGORY_OPENABLE)
        type = "*/*"
        if (multiple) putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
    }

    /** Handles both single-file results and ClipData multi-file selections (which parseResult drops). */
    private fun extractUris(resultCode: Int, data: Intent?): Array<Uri>? {
        if (resultCode != Activity.RESULT_OK || data == null) return null
        val clip = data.clipData
        if (clip != null && clip.itemCount > 0) {
            val uris = (0 until clip.itemCount).mapNotNull { clip.getItemAt(it)?.uri }
            if (uris.isNotEmpty()) return uris.toTypedArray()
        }
        return WebChromeClient.FileChooserParams.parseResult(resultCode, data)
    }
}
