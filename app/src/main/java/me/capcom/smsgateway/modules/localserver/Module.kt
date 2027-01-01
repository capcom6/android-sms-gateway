package me.capcom.smsgateway.modules.localserver

import me.capcom.smsgateway.modules.localserver.tls.CertificateStore
import org.koin.android.ext.koin.androidContext
import org.koin.core.module.dsl.singleOf
import org.koin.dsl.module

internal const val MODULE_NAME = "localserver"

val localserverModule = module {
    singleOf(::LocalServerService)
    // not backed up: the private key must stay on the device
    single { CertificateStore(androidContext().noBackupFilesDir) }
}
