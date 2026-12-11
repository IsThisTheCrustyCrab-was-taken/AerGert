package de.seemoo.at_tracking_detection.ui.onboarding

import android.os.Bundle
import android.view.View
import androidx.fragment.app.Fragment
import com.github.appintro.SlidePolicy
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import de.seemoo.at_tracking_detection.R
import de.seemoo.at_tracking_detection.util.AppUsageTracker

/**
 * Onboarding slide asking for "Usage access" (PACKAGE_USAGE_STATS). The permission can only be
 * granted on a system settings screen, so the slide links there and reflects the result when
 * the user comes back. The app cannot be used without it: the slide blocks Next, swiping and
 * Done until access is granted.
 */
class UsageAccessFragment : Fragment(R.layout.fragment_usage_access), SlidePolicy {

    private var button: MaterialButton? = null

    override val isPolicyRespected: Boolean
        get() = AppUsageTracker.hasUsageStatsPermission(requireContext())

    override fun onUserIllegallyRequestedNextPage() {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.onboarding_usage_access_required_title)
            .setIcon(R.drawable.ic_baseline_error_outline_24)
            .setMessage(R.string.onboarding_usage_access_required_message)
            .setPositiveButton(R.string.onboarding_usage_access_button) { _, _ -> openSettings() }
            .setNegativeButton(R.string.cancel_button, null)
            .show()
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        button = view.findViewById<MaterialButton>(R.id.onboarding_usage_access_button).apply {
            setOnClickListener { openSettings() }
        }
    }

    override fun onResume() {
        super.onResume()
        // Called again when the user returns from the system settings screen
        updateButtonState()
    }

    override fun onDestroyView() {
        button = null
        super.onDestroyView()
    }

    private fun openSettings() {
        AppUsageTracker.openUsageAccessSettings(requireActivity())
    }

    private fun updateButtonState() {
        val granted = AppUsageTracker.hasUsageStatsPermission(requireContext())
        button?.apply {
            isEnabled = !granted
            setText(
                if (granted) R.string.onboarding_usage_access_granted
                else R.string.onboarding_usage_access_button,
            )
            setIconResource(
                if (granted) R.drawable.ic_baseline_check_24
                else R.drawable.ic_baseline_open_in_new_24,
            )
        }
    }

    companion object {
        fun newInstance() = UsageAccessFragment()
    }
}
