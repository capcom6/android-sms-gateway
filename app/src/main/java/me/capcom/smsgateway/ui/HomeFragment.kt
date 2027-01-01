package me.capcom.smsgateway.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.os.Build
import android.os.Bundle
import android.text.Html
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.method.LinkMovementMethod
import android.text.style.ClickableSpan
import android.text.style.URLSpan
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.text.toSpanned
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.fragment.app.setFragmentResultListener
import androidx.lifecycle.MediatorLiveData
import androidx.lifecycle.lifecycleScope
import io.ktor.http.Url
import io.ktor.http.hostWithPort
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import me.capcom.smsgateway.R
import me.capcom.smsgateway.databinding.FragmentHomeBinding
import me.capcom.smsgateway.helpers.SettingsHelper
import me.capcom.smsgateway.modules.connection.ConnectionService
import me.capcom.smsgateway.modules.events.EventBus
import me.capcom.smsgateway.modules.gateway.GatewayService
import me.capcom.smsgateway.modules.gateway.GatewaySettings
import me.capcom.smsgateway.modules.gateway.events.DeviceRegisteredEvent
import me.capcom.smsgateway.modules.localserver.LocalServerService
import me.capcom.smsgateway.modules.localserver.LocalServerSettings
import me.capcom.smsgateway.modules.localserver.events.IPReceivedEvent
import me.capcom.smsgateway.modules.orchestrator.OrchestratorService
import me.capcom.smsgateway.ui.dialogs.FirstStartDialogFragment
import org.koin.android.ext.android.inject

class HomeFragment : Fragment() {

    private var registrationInFlight = false

    private var _binding: FragmentHomeBinding? = null
    private val binding get() = _binding!!

    private val settingsHelper: SettingsHelper by inject()
    private val localServerSettings: LocalServerSettings by inject()
    private val gatewaySettings: GatewaySettings by inject()
    private val connectionService: ConnectionService by inject()

    private val events: EventBus by inject()

    private val localServerSvc: LocalServerService by inject()
    private val gatewaySvc: GatewayService by inject()

    private val orchestratorSvc: OrchestratorService by inject()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setFragmentResultListener(FirstStartDialogFragment.REQUEST_KEY) { _, data ->
            when (FirstStartDialogFragment.getResult(data)) {
                FirstStartDialogFragment.Result.Canceled -> {
                    Toast.makeText(
                        requireContext(),
                        "Operation cancelled",
                        Toast.LENGTH_SHORT
                    )
                        .show()
                    return@setFragmentResultListener
                }

                FirstStartDialogFragment.Result.SignUp -> {
                    registerAndStart(GatewayService.RegistrationMode.Anonymous)
                }

                FirstStartDialogFragment.Result.SignIn -> {
                    registerAndStart(
                        GatewayService.RegistrationMode.WithCredentials(
                            FirstStartDialogFragment.getUsername(data),
                            FirstStartDialogFragment.getPassword(data),
                        )
                    )
                }

                FirstStartDialogFragment.Result.SignInByCode -> {
                    registerAndStart(
                        GatewayService.RegistrationMode.WithCode(
                            FirstStartDialogFragment.getCode(data)
                        )
                    )
                }
            }
        }
    }

    private fun registerAndStart(mode: GatewayService.RegistrationMode) {
        // Each registration creates a separate account and device, and the last response
        // wins, so a second request must not start while one is still in flight.
        if (registrationInFlight) {
            Log.d(javaClass.name, "Device registration already in progress")
            return
        }
        registrationInFlight = true
        setStartEnabled(false)

        lifecycleScope.launch {
            try {
                // Capture the application context up front: the fragment may be detached by
                // the time the network call returns, and requireContext() would then throw.
                val appContext = requireContext().applicationContext
                gatewaySvc.registerDevice(
                    appContext,
                    null,
                    mode
                )
                requestPermissionsAndStart()
            } catch (e: CancellationException) {
                // Lifecycle cancellation, not a registration failure: keep it propagating
                // instead of reporting it as an error.
                throw e
            } catch (e: Exception) {
                // `context` rather than `requireContext()`: the fragment may already be
                // detached, and requiring a context here would throw outside the handler.
                val ctx = context ?: return@launch
                Toast.makeText(
                    ctx,
                    "Failed to register device: ${e.message}",
                    Toast.LENGTH_LONG
                ).show()
            } finally {
                registrationInFlight = false
                setStartEnabled(true)
            }
        }
    }

    private fun setStartEnabled(enabled: Boolean) {
        _binding?.buttonStart?.isEnabled = enabled
    }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentHomeBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        binding.textLocalIP.movementMethod = LinkMovementMethod.getInstance()
        binding.textPublicIP.movementMethod = LinkMovementMethod.getInstance()
        binding.textLocalUsername.movementMethod = LinkMovementMethod.getInstance()
        binding.textLocalPassword.movementMethod = LinkMovementMethod.getInstance()
        binding.textLocalDeviceId.movementMethod = LinkMovementMethod.getInstance()
        binding.textRemoteDeviceId.movementMethod = LinkMovementMethod.getInstance()
        binding.textRemoteUsername.movementMethod = LinkMovementMethod.getInstance()
        binding.textRemotePassword.movementMethod = LinkMovementMethod.getInstance()

        binding.switchAutostart.isChecked = settingsHelper.autostart

        binding.switchAutostart.setOnCheckedChangeListener { _, isChecked ->
            settingsHelper.autostart = isChecked
        }
        binding.switchUseRemoteServer.setOnCheckedChangeListener { _, isChecked ->
            if (isChecked != gatewaySettings.enabled) {
                restartRequiredNotification()
            }

            gatewaySettings.enabled = isChecked
            binding.layoutRemoteServer.isVisible = isChecked
            binding.textConnectionStatus.isVisible = isChecked
        }
        binding.switchUseLocalServer.setOnCheckedChangeListener { _, isChecked ->
            if (isChecked != localServerSettings.enabled) {
                restartRequiredNotification()
            }

            localServerSettings.enabled = isChecked
            binding.layoutLocalServer.isVisible = isChecked
        }

        binding.buttonStart.setOnClickListener {
            val isRunning = stateLiveData.value ?: false
            actionStart(!isRunning)
        }

//        if (settingsHelper.autostart) {
//            actionStart(true)
//        }

        viewLifecycleOwner.lifecycleScope.launch {
            events.collect<DeviceRegisteredEvent.Success> { _ ->
                renderCloudRegistration()
            }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            events.collect<DeviceRegisteredEvent.Failure> { event ->
                binding.textRemoteAddress.text = getString(R.string.address_is, event.server)

                binding.textRemoteUsername.text = getString(R.string.not_registered)
                binding.textRemotePassword.text = getString(R.string.n_a)

                // Set Cloud Server Device ID (even for failure cases)
                binding.textRemoteDeviceId.text = gatewaySettings.deviceId?.let {
                    makeCopyableLink(
                        Html.fromHtml(
                            "<a href>$it</a>"
                        )
                    )
                } ?: getString(R.string.n_a)

                Toast.makeText(
                    requireContext(),
                    getString(R.string.failed_to_register_device, event.reason),
                    Toast.LENGTH_LONG
                ).show()
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            events.collect<IPReceivedEvent> { event ->
                binding.textLocalUsername.text = makeCopyableLink(
                    Html.fromHtml(
                        "<a href>${localServerSettings.username}</a>"
                    )
                )
                binding.textLocalPassword.text = makeCopyableLink(
                    Html.fromHtml(
                        "<a href>${localServerSettings.password}</a>"
                    )
                )

                val scheme = if (localServerSettings.https) "https://" else ""

                binding.textLocalIP.text = event.localIP?.let {
                    makeCopyableLink(
                        Html.fromHtml(
                            getString(
                                R.string.settings_local_address_is,
                                scheme + event.localIP,
                                localServerSettings.port
                            )
                        )
                    )

                } ?: getString(R.string.not_available)

                binding.textPublicIP.text = event.publicIP?.let {
                    makeCopyableLink(
                        Html.fromHtml(
                            getString(
                                R.string.settings_public_address_is,
                                scheme + event.publicIP,
                                localServerSettings.port
                            )
                        )
                    )
                } ?: getString(R.string.not_available)

                // Set Local Server Device ID
                binding.textLocalDeviceId.text = localServerSettings.deviceId?.let {
                    makeCopyableLink(
                        Html.fromHtml(
                            "<a href>$it</a>"
                        )
                    )
                } ?: getString(R.string.n_a)
            }
        }

        stateLiveData.observe(viewLifecycleOwner) { isRunning ->
            binding.buttonStart.apply {
                text = getString(
                    if (isRunning) R.string.button_stop_service
                    else R.string.button_start_service
                )
                backgroundTintList = ColorStateList.valueOf(
                    ContextCompat.getColor(
                        requireContext(),
                        if (isRunning) R.color.red_800 else R.color.grey_700
                    )
                )
            }
        }

        connectionService.status.observe(viewLifecycleOwner) {
            binding.textConnectionStatus.apply {
                isVisible = binding.switchUseRemoteServer.isChecked
                isEnabled = it
                text = when (it) {
                    true -> context.getString(R.string.internet_connection_available)
                    false -> context.getString(R.string.internet_connection_unavailable)
                }
            }
        }
    }

    private fun makeCopyableLink(source: Spanned): Spanned {
        val builder = SpannableStringBuilder(source)
        val spans = builder.getSpans(0, builder.length, URLSpan::class.java)
        for (span in spans) {
            val innerText = builder.subSequence(
                builder.getSpanStart(span),
                builder.getSpanEnd(span)
            ).toString()
            val clickableSpan = object : ClickableSpan() {

                override fun onClick(widget: View) {
                    val clipboard = requireContext().getSystemService(
                        Context.CLIPBOARD_SERVICE
                    ) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("", innerText))
                    if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.S_V2)
                        Toast.makeText(context, R.string.copied_to_clipboard, Toast.LENGTH_SHORT)
                            .show()
                }
            }
            builder.setSpan(
                clickableSpan,
                builder.getSpanStart(span),
                builder.getSpanEnd(span),
                builder.getSpanFlags(span)
            )
            builder.removeSpan(span)
        }

        return builder.toSpanned()
    }

    internal fun cloudServerAddress(serverUrl: String): String? {
        if (serverUrl.isBlank()) return null
        return try {
            val url = Url(serverUrl)
            url.hostWithPort.takeIf { url.host.isNotBlank() }
        } catch (_: Exception) {
            null
        }
    }

    private fun renderCloudRegistration() {
        val view = _binding ?: return
        val info = gatewaySettings.registrationInfo
        fun copyable(value: String): Spanned = makeCopyableLink(
            Html.fromHtml("<a href>${TextUtils.htmlEncode(value)}</a>")
        )
        view.textRemoteAddress.text = getString(
            R.string.address_is,
            info?.serverURL ?: cloudServerAddress(gatewaySettings.serverUrl)
                ?: getString(R.string.n_a)
        )
        view.textRemoteUsername.text = info?.login?.let(::copyable)
            ?: getString(R.string.not_registered)
        view.textRemotePassword.text = when {
            info == null -> getString(R.string.n_a)
            info.password == null -> getString(R.string.password_hidden)
            else -> copyable(info.password)
        }
        view.textRemoteDeviceId.text = info?.id?.let(::copyable)
            ?: getString(R.string.n_a)
    }

    override fun onResume() {
        super.onResume()

        binding.switchUseRemoteServer.isChecked = gatewaySettings.enabled
        binding.switchUseLocalServer.isChecked = localServerSettings.enabled
        renderCloudRegistration()
    }

    private fun actionStart(start: Boolean) {
        if (start) {
            if (registrationInFlight) {
                Log.d(javaClass.name, "Device registration already in progress")
                return
            }

            if (gatewaySettings.enabled
                && gatewaySettings.registrationInfo == null
            ) {
                cloudFirstStart()
                return
            }

            requestPermissionsAndStart()
        } else {
            stop()
        }
    }

    private fun cloudFirstStart() {
        FirstStartDialogFragment.newInstance()
            .show(parentFragmentManager, "signin")
    }

    private fun stop() {
        orchestratorSvc.stop(requireContext())
    }

    private fun start() {
        orchestratorSvc.start(requireContext().applicationContext, false)
    }

    private fun requestPermissionsAndStart() {
        val permissionsRequired =
            listOf(
                Manifest.permission.READ_PHONE_STATE,
                Manifest.permission.READ_SMS,
                Manifest.permission.RECEIVE_SMS,
                Manifest.permission.SEND_SMS,
                Manifest.permission.RECEIVE_MMS,
                Manifest.permission.READ_PHONE_NUMBERS.takeIf { Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU },
            )
                .filterNotNull()
                .filter {
                    ContextCompat.checkSelfPermission(
                        requireContext(),
                        it
                    ) != PackageManager.PERMISSION_GRANTED
                }

        if (permissionsRequired.isEmpty()) {
            start()
            return
        }

        permissionsRequest.launch(permissionsRequired.toTypedArray())
    }

    private fun restartRequiredNotification() {
        if (this.stateLiveData.value != true) {
            return
        }

        Toast.makeText(
            requireContext(),
            getString(R.string.to_apply_the_changes_restart_the_app_using_the_button_below),
            Toast.LENGTH_SHORT
        ).show()
    }

    private val permissionsRequest = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        if (result.values.all { it }) {
            // Permission is granted. Continue the action or workflow in your
            // app.
            Log.d(javaClass.name, "Permissions granted")
        } else {
            Toast.makeText(
                requireContext(),
                "Not all permissions granted, some features may not work",
                Toast.LENGTH_SHORT
            )
                .show()
        }

        start()
    }

    private val stateLiveData by lazy {
        object : MediatorLiveData<Boolean>() {
            private var gatewayStatus = false
            private var localServerStatus = false

            init {
                addSource(gatewaySvc.isActiveLiveData(requireContext())) {
                    gatewayStatus = it

                    value = gatewayStatus || localServerStatus
                }
                addSource(localServerSvc.isActiveLiveData(requireContext())) {
                    localServerStatus = it

                    value = gatewayStatus || localServerStatus
                }
            }
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    companion object {
        @JvmStatic
        fun newInstance() =
            HomeFragment()
    }
}
