/*
 * Copyright (c) 2019 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.ftpserver

import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.Fragment
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import me.zhanghai.android.files.R
import me.zhanghai.android.files.databinding.FtpServerFragmentBinding
import me.zhanghai.android.files.provider.ftp.client.Authority
import me.zhanghai.android.files.util.FrostedGlassHelper
import me.zhanghai.android.files.util.dpToDimensionPixelSize
import me.zhanghai.android.files.util.getColorByAttr
import me.zhanghai.android.files.util.showToast

class FtpServerFragment : Fragment() {
    private lateinit var binding: FtpServerFragmentBinding

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View =
        FtpServerFragmentBinding.inflate(inflater, container, false)
            .also { binding = it }
            .root

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        super.onActivityCreated(savedInstanceState)

        val activity = requireActivity() as AppCompatActivity
        activity.setSupportActionBar(binding.toolbar)
        activity.supportActionBar!!.setDisplayHomeAsUpEnabled(true)

        binding.nearbyDevicesCard.background = FrostedGlassHelper.createFrostedGlassDrawable(
            requireContext(),
            cornerRadiusDp = -1f,
            fillAlpha = 200,
            strokeAlpha = 24
        )
        binding.connectLanIpButton.setOnClickListener { showManualLanConnectDialog() }

        FtpLanDiscovery.discoveredDevicesLiveData.observe(viewLifecycleOwner) { devices ->
            renderDiscoveredDevices(devices)
        }
    }

    override fun onStart() {
        super.onStart()
        FtpLanDiscovery.startDiscovery(requireContext())
    }

    override fun onStop() {
        FtpLanDiscovery.stopDiscovery(requireContext())
        super.onStop()
    }

    private fun renderDiscoveredDevices(devices: List<DiscoveredFtpDevice>) {
        val context = requireContext()
        binding.nearbyStatusText.text = if (devices.isEmpty()) {
            getString(R.string.ftp_lan_scanning)
        } else {
            getString(R.string.ftp_lan_found_count, devices.size)
        }
        binding.nearbyDevicesList.removeAllViews()
        for (device in devices) {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(
                    0,
                    context.dpToDimensionPixelSize(6),
                    0,
                    context.dpToDimensionPixelSize(6)
                )
            }
            val infoCol = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
                ).apply { marginEnd = context.dpToDimensionPixelSize(8) }
            }
            infoCol.addView(TextView(context).apply {
                text = device.displayName
                textSize = 15f
                setTextColor(context.getColorByAttr(android.R.attr.textColorPrimary))
            })
            infoCol.addView(TextView(context).apply {
                text = device.url
                textSize = 12f
                setTextColor(context.getColorByAttr(android.R.attr.textColorSecondary))
            })
            val connectBtn = MaterialButton(context).apply {
                text = getString(R.string.ftp_lan_connect)
                setOnClickListener {
                    if (device.anonymous) {
                        FtpLanDiscovery.connectToLanFtp(
                            context = context,
                            host = device.host,
                            port = device.port,
                            customName = device.displayName
                        )
                    } else {
                        showCredentialsDialog(device.host, device.port, device.username, device.displayName)
                    }
                }
            }
            row.addView(infoCol)
            row.addView(connectBtn)
            binding.nearbyDevicesList.addView(row)
        }
    }

    private fun showManualLanConnectDialog() {
        val context = requireContext()
        val pad = context.dpToDimensionPixelSize(20)
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, context.dpToDimensionPixelSize(12), pad, 0)
        }
        val addressLayout = TextInputLayout(context).apply {
            hint = getString(R.string.ftp_lan_connect_ip_hint)
        }
        val addressEdit = TextInputEditText(context).apply {
            setSingleLine(true)
        }
        addressLayout.addView(addressEdit)

        val userLayout = TextInputLayout(context).apply {
            hint = getString(R.string.ftp_lan_username_hint)
        }
        val userEdit = TextInputEditText(context).apply {
            setSingleLine(true)
        }
        userLayout.addView(userEdit)

        val passLayout = TextInputLayout(context).apply {
            hint = getString(R.string.ftp_lan_password_hint)
        }
        val passEdit = TextInputEditText(context).apply {
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        passLayout.addView(passEdit)

        container.addView(addressLayout)
        container.addView(userLayout)
        container.addView(passLayout)

        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.ftp_lan_connect_ip)
            .setView(container)
            .setPositiveButton(R.string.ftp_lan_connect) { _, _ ->
                val parsed = FtpLanUrlParser.parseLanAddress(addressEdit.text?.toString().orEmpty())
                if (parsed == null) {
                    showToast(R.string.ftp_lan_invalid_address)
                    return@setPositiveButton
                }
                val (host, port) = parsed
                FtpLanDiscovery.connectToLanFtp(
                    context = context,
                    host = host,
                    port = port,
                    username = userEdit.text?.toString()?.trim().orEmpty()
                        .ifEmpty { Authority.ANONYMOUS_USERNAME },
                    password = passEdit.text?.toString().orEmpty()
                )
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showCredentialsDialog(
        host: String,
        port: Int,
        defaultUser: String,
        displayName: String
    ) {
        val context = requireContext()
        val pad = context.dpToDimensionPixelSize(20)
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, context.dpToDimensionPixelSize(12), pad, 0)
        }
        val userLayout = TextInputLayout(context).apply {
            hint = getString(R.string.ftp_lan_username_hint)
        }
        val userEdit = TextInputEditText(context).apply {
            setSingleLine(true)
            setText(defaultUser)
        }
        userLayout.addView(userEdit)

        val passLayout = TextInputLayout(context).apply {
            hint = getString(R.string.ftp_lan_password_hint)
        }
        val passEdit = TextInputEditText(context).apply {
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        passLayout.addView(passEdit)

        container.addView(userLayout)
        container.addView(passLayout)

        MaterialAlertDialogBuilder(context)
            .setTitle(getString(R.string.ftp_lan_credentials_title, displayName))
            .setView(container)
            .setPositiveButton(R.string.ftp_lan_connect) { _, _ ->
                FtpLanDiscovery.connectToLanFtp(
                    context = context,
                    host = host,
                    port = port,
                    username = userEdit.text?.toString()?.trim().orEmpty(),
                    password = passEdit.text?.toString().orEmpty(),
                    customName = displayName
                )
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }
}
