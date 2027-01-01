package me.capcom.smsgateway.ui.settings

import android.os.Bundle
import android.text.InputType
import android.util.Log
import androidx.lifecycle.lifecycleScope
import androidx.preference.EditTextPreference
import androidx.preference.Preference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.capcom.smsgateway.R
import me.capcom.smsgateway.modules.localserver.LocalServerSettings
import me.capcom.smsgateway.modules.localserver.tls.CertificateStore
import me.capcom.smsgateway.modules.localserver.tls.CertificateStoreException
import me.capcom.smsgateway.modules.localserver.tls.PrivateAddresses
import me.capcom.smsgateway.modules.localserver.tls.ServerCertificate
import me.capcom.smsgateway.modules.localserver.tls.missingAddresses
import org.koin.android.ext.android.inject
import java.text.DateFormat

class LocalServerSettingsFragment : BasePreferenceFragment() {
    private val settings by inject<LocalServerSettings>()
    private val certificateStore by inject<CertificateStore>()

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        setPreferencesFromResource(R.xml.local_server_preferences, rootKey)

        findPreference<Preference>("transient.device_id")?.summary =
            settings.deviceId ?: getString(R.string.n_a)
        findPreference<Preference>("transient.jwt_regenerate_secret")?.setOnPreferenceClickListener {
            androidx.appcompat.app.AlertDialog.Builder(requireContext())
                .setTitle(R.string.jwt_regenerate_secret)
                .setMessage(R.string.confirm_regenerate_jwt_secret)
                .setPositiveButton(R.string.confirm) { _, _ ->
                    settings.regenerateJwtSecret()
                    showToast(getString(R.string.jwt_secret_regenerated))
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
            true
        }

        findPreference<Preference>("transient.certificate_regenerate")?.setOnPreferenceClickListener {
            androidx.appcompat.app.AlertDialog.Builder(requireContext())
                .setTitle(R.string.certificate_regenerate)
                .setMessage(R.string.confirm_regenerate_certificate)
                .setPositiveButton(R.string.confirm) { _, _ -> regenerateCertificate() }
                .setNegativeButton(R.string.cancel, null)
                .show()
            true
        }

        findPreference<EditTextPreference>("localserver.PORT")?.setOnPreferenceChangeListener { _, newValue ->
            val value = newValue as? String
            val intValue = value?.toIntOrNull()
            if (intValue == null || intValue < 1024 || intValue > 65535) {
                showToast(
                    getString(
                        R.string.is_not_a_valid_port_must_be_between_1024_and_65535,
                        value
                    )
                )
                return@setOnPreferenceChangeListener false
            }

            true
        }

        findPreference<EditTextPreference>("localserver.USERNAME")?.setOnPreferenceChangeListener { _, newValue ->
            val value = newValue as? String
            if ((value?.length ?: 0) < 3) {
                showToast(getString(R.string.username_must_be_at_least_3_characters))
                return@setOnPreferenceChangeListener false
            }

            true
        }
        findPreference<EditTextPreference>("localserver.PASSWORD")?.setOnPreferenceChangeListener { _, newValue ->
            val value = newValue as? String
            if ((value?.length ?: 0) < 8) {
                showToast(getString(R.string.password_must_be_at_least_8_characters))
                return@setOnPreferenceChangeListener false
            }

            true
        }

        findPreference<EditTextPreference>("localserver.JWT_TTL_SECONDS")?.setOnPreferenceChangeListener { _, newValue ->
            val value = newValue as? String
            val ttl = value?.toLongOrNull()
            if (ttl == null || ttl <= 0 || ttl > LocalServerSettings.MAX_JWT_TTL_SECONDS) {
                showToast(getString(R.string.jwt_ttl_must_be_between_1_second_and_365_days))
                return@setOnPreferenceChangeListener false
            }

            true
        }
    }

    override fun onResume() {
        super.onResume()

        // the certificate may have been created by the server in the meantime
        refreshCertificate()
    }

    private fun regenerateCertificate() {
        viewLifecycleOwner.lifecycleScope.launch {
            val message = try {
                withContext(Dispatchers.IO) { certificateStore.recreate() }
                R.string.certificate_regenerated
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Cannot regenerate the certificate: ${e.javaClass.simpleName}")
                R.string.certificate_regeneration_failed
            }
            showToast(message)
            refreshCertificate()
        }
    }

    private fun refreshCertificate() {
        viewLifecycleOwner.lifecycleScope.launch {
            var certificate: ServerCertificate? = null
            var unreadable = false
            var missing = emptyList<String>()
            withContext(Dispatchers.IO) {
                try {
                    certificate = certificateStore.load()
                } catch (e: CertificateStoreException) {
                    unreadable = true
                }
                certificate?.let {
                    // only a hint: the screen stays usable if the interfaces cannot be listed
                    missing = runCatching {
                        missingAddresses(it.addresses, PrivateAddresses.list())
                    }.getOrDefault(emptyList())
                }
            }
            showCertificate(certificate, unreadable, missing)
        }
    }

    private fun showCertificate(
        certificate: ServerCertificate?,
        unreadable: Boolean,
        missing: List<String>,
    ) {
        findPreference<Preference>("transient.certificate_fingerprint")?.apply {
            summary = certificate?.fingerprint ?: getString(
                if (unreadable) R.string.certificate_unreadable
                else R.string.certificate_not_created
            )
            isCopyingEnabled = certificate != null
        }
        findPreference<Preference>("transient.certificate_expiry")?.apply {
            summary = certificate?.let {
                DateFormat.getDateInstance(DateFormat.LONG).format(it.expiresAt)
            }
            isVisible = certificate != null
        }
        findPreference<Preference>("transient.certificate_warning")?.apply {
            summary = getString(
                R.string.certificate_address_missing_summary,
                missing.joinToString()
            )
            isVisible = missing.isNotEmpty()
        }
    }

    override fun onDisplayPreferenceDialog(preference: Preference) {
        if (preference.key == "localserver.PORT"
            || preference.key == "localserver.JWT_TTL_SECONDS"
        ) {
            (preference as EditTextPreference).setOnBindEditTextListener {
                it.inputType = InputType.TYPE_CLASS_NUMBER
                it.setSelectAllOnFocus(true)
                it.selectAll()
            }
        }

        if (preference.key == "localserver.PASSWORD"
            || preference.key == "localserver.USERNAME"
        ) {
            (preference as EditTextPreference).setOnBindEditTextListener {
                it.inputType = InputType.TYPE_CLASS_TEXT
                it.setSelectAllOnFocus(true)
                it.selectAll()
            }
        }

        super.onDisplayPreferenceDialog(preference)
    }

    private companion object {
        const val TAG = "LocalServerSettings"
    }
}
