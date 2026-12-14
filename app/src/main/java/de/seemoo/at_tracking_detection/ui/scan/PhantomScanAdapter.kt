package de.seemoo.at_tracking_detection.ui.scan

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.navigation.findNavController
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import de.seemoo.at_tracking_detection.ATTrackingDetectionApplication
import de.seemoo.at_tracking_detection.R
import de.seemoo.at_tracking_detection.database.models.device.BaseDevice
import de.seemoo.at_tracking_detection.database.models.device.DeviceManager
import de.seemoo.at_tracking_detection.detection.PhantomTrackerSpec
import de.seemoo.at_tracking_detection.util.Utility
import timber.log.Timber

/**
 * One phantom tracker on the manual scan screen, as the server listed it when the scan started.
 * [device] is the stored device, or one built from [spec] if it has not been recorded yet.
 */
data class PhantomScanItem(
    val spec: PhantomTrackerSpec,
    val device: BaseDevice,
    val highRisk: Boolean,
)

class PhantomScanAdapter :
    ListAdapter<PhantomScanItem, PhantomScanAdapter.ViewHolder>(PhantomScanDiffCallback()) {

    class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        private val logo: ImageView = view.findViewById(R.id.scan_device_logo)
        private val name: TextView = view.findViewById(R.id.scan_result_device_name)
        private val signal: ImageView = view.findViewById(R.id.scan_signal_strength)

        fun bind(item: PhantomScanItem) {
            logo.setImageDrawable(item.device.getDrawable())
            name.text = item.device.getDeviceNameWithID()
            signal.setImageResource(
                when (Utility.dbmToQuality(item.spec.rssi)) {
                    0 -> R.drawable.ic_signal_low
                    1 -> R.drawable.ic_signal_middle_low
                    2 -> R.drawable.ic_signal_middle_high
                    else -> R.drawable.ic_signal_high
                }
            )
            itemView.setOnClickListener { openDetails(item) }
        }

        private fun openDetails(item: PhantomScanItem) {
            val address = item.spec.address
            // A phantom is only stored once a scan has recorded it, which happens when a scan ends
            val stored = ATTrackingDetectionApplication.getCurrentApp()?.deviceRepository?.getDevice(address)
            if (stored == null) {
                Toast.makeText(itemView.context, R.string.phantom_scan_details_after_scan, Toast.LENGTH_SHORT).show()
                return
            }
            try {
                itemView.findNavController().navigate(
                    ScanFragmentDirections.actionScanToTrackingFragment(
                        deviceAddress = address,
                        deviceTypeAsString = DeviceManager.deviceTypeToString(item.spec.type),
                    )
                )
            } catch (e: Exception) {
                Timber.e(e, "Navigation to TrackingFragment failed for $address")
            }
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder =
        ViewHolder(LayoutInflater.from(parent.context).inflate(R.layout.item_scan_result, parent, false))

    override fun onBindViewHolder(holder: ViewHolder, position: Int) = holder.bind(getItem(position))
}

class PhantomScanDiffCallback : DiffUtil.ItemCallback<PhantomScanItem>() {
    override fun areItemsTheSame(oldItem: PhantomScanItem, newItem: PhantomScanItem) =
        oldItem.spec.address == newItem.spec.address

    override fun areContentsTheSame(oldItem: PhantomScanItem, newItem: PhantomScanItem) =
        oldItem.spec == newItem.spec && oldItem.highRisk == newItem.highRisk &&
            oldItem.device.name == newItem.device.name
}
