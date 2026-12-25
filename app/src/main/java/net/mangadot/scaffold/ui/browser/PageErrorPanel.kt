package net.mangadot.scaffold.ui.browser

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.view.View
import net.mangadot.scaffold.databinding.LayoutPageErrorBinding
import net.mangadot.scaffold.ui.theme.CosmicThemeStore

/** Covers a page that didn't open with what went wrong and a way on. */
class PageErrorPanel(
    private val binding: LayoutPageErrorBinding,
    private val onRetry: () -> Unit,
    private val onBack: () -> Unit
) {

    init {
        binding.errorBtnRetry.setOnClickListener {
            binding.errorBtnRetry.isEnabled = false
            binding.errorBtnRetry.text = "Trying..."
            onRetry()
        }
        binding.errorBtnBack.setOnClickListener { onBack() }
    }

    fun show(error: PageError?) {
        if (error == null) {
            binding.root.visibility = View.GONE
            return
        }
        // Opaque, since WebView's own error page is underneath
        if (binding.root.visibility != View.VISIBLE) CosmicThemeStore.load(binding.root.context).applyBackground(binding.root)
        binding.errorTvTitle.text = error.title
        binding.errorTvMessage.text = error.message
        binding.errorTvCode.text = error.code
        binding.errorBtnRetry.isEnabled = true
        binding.errorBtnRetry.text = "Try again"
        binding.root.visibility = View.VISIBLE
    }

    companion object {
        fun isOnline(context: Context): Boolean {
            val manager = context.getSystemService(ConnectivityManager::class.java)
            return manager.getNetworkCapabilities(manager.activeNetwork)
                ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        }
    }
}
