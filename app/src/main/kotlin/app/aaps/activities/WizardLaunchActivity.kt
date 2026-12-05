package app.aaps.activities

import android.app.Activity
import android.content.Intent
import android.os.Build
import android.os.Bundle
import app.aaps.ComposeMainActivity

/**
 * Entry point for external apps that want to open the Bolus Wizard with pre-filled carbs, or the
 * Carbs dialog with pre-filled extended carbs (eCarbs). Validates the caller and the values, hands
 * them to [ExternalCarbsRequest] and brings [ComposeMainActivity] to the front, which then opens the
 * matching dialog. Nothing is delivered or recorded until the user confirms it in AAPS's own dialog.
 *
 * Intent contract:
 *   action: info.nightscout.androidaps.action.OPEN_BOLUS_WIZARD
 *   extras:
 *     carbs  (int,    required, 1..150, grams)
 *     notes  (string, optional)
 *     source (string, optional, free-form caller tag)
 *
 *   action: info.nightscout.androidaps.action.OPEN_CARBS_DIALOG
 *   extras:
 *     carbs    (int,    required, 1..150, grams)
 *     duration (int,    optional, 0..10, hours; > 0 makes them eCarbs)
 *     notes    (string, optional)
 *     source   (string, optional, free-form caller tag)
 *
 * A plain Activity without injection on purpose: it needs nothing from the graph.
 */
class WizardLaunchActivity : Activity() {

    companion object {

        const val ACTION_OPEN_BOLUS_WIZARD = "info.nightscout.androidaps.action.OPEN_BOLUS_WIZARD"
        const val ACTION_OPEN_CARBS_DIALOG = "info.nightscout.androidaps.action.OPEN_CARBS_DIALOG"
        const val EXTRA_CARBS = "carbs"
        const val EXTRA_DURATION = "duration"
        const val EXTRA_NOTES = "notes"
        const val EXTRA_SOURCE = "source"

        private const val MAX_CARBS = 150

        // Same bound as AAPS's own Carbs dialog (HardLimits.MAX_CARBS_DURATION_HOURS).
        private const val MAX_DURATION_HOURS = 10

        // Add one package per line for each external app you trust to prefill carbs.
        private val ALLOWED_CALLERS = setOf(
            "com.diabite.app",
            "at.macrotracker.macrotracker",
            // e.g. also add "de.be10.carbcam" here if you use CarbCam too.
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        request()?.let {
            ExternalCarbsRequest.post(it)
            startActivity(
                Intent(this, ComposeMainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            )
        }
        finish()
    }

    private fun request(): ExternalCarbsRequest? {
        if (resolveCaller() !in ALLOWED_CALLERS) return null
        val carbs = intent.getIntExtra(EXTRA_CARBS, 0)
        if (carbs <= 0 || carbs > MAX_CARBS) return null
        val notes = intent.getStringExtra(EXTRA_NOTES) ?: ""
        return when (intent.action) {
            ACTION_OPEN_BOLUS_WIZARD -> ExternalCarbsRequest.BolusWizard(carbs, notes)

            ACTION_OPEN_CARBS_DIALOG -> {
                val duration = intent.getIntExtra(EXTRA_DURATION, 0)
                if (duration < 0 || duration > MAX_DURATION_HOURS) null
                else ExternalCarbsRequest.CarbsDialog(carbs, duration, notes)
            }

            else                     -> null
        }
    }

    /**
     * Android 14+: the system-attested launcher package, which a caller can't forge — it's only
     * reported when the caller opts in via ActivityOptions.setShareIdentityEnabled(true) (DiaBite
     * does), so callers that don't opt in are rejected. Older Android has no attested source for a
     * plain startActivity: callingPackage is null there, and referrer comes from
     * Intent.EXTRA_REFERRER, which any app can set — kept only as a weaker fallback.
     */
    private fun resolveCaller(): String? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) launchedFromPackage
        else callingPackage ?: referrer?.host
}

/**
 * A validated request from [WizardLaunchActivity], waiting for [ComposeMainActivity] to show it.
 *
 * Kept in memory rather than in intent extras: ComposeMainActivity is exported (it is the launcher),
 * so any app could put extras on an intent to it and skip the caller check above. Only code in this
 * process can post here. Taking the request consumes it, so a later return to AAPS doesn't reopen it.
 */
sealed class ExternalCarbsRequest {

    data class BolusWizard(val carbs: Int, val notes: String) : ExternalCarbsRequest()
    data class CarbsDialog(val carbs: Int, val durationHours: Int, val notes: String) : ExternalCarbsRequest()

    companion object {

        @Volatile private var pending: ExternalCarbsRequest? = null

        fun post(request: ExternalCarbsRequest) {
            pending = request
        }

        @Synchronized
        fun take(): ExternalCarbsRequest? = pending.also { pending = null }

        fun isPending(): Boolean = pending != null
    }
}
