import me.capcom.smsgateway.modules.health.HealthService
import me.capcom.smsgateway.modules.health.monitors.BatteryMonitor
import me.capcom.smsgateway.modules.health.monitors.SignalMonitor
import org.koin.core.module.dsl.singleOf
import org.koin.dsl.module

val healthModule = module {
    singleOf(::BatteryMonitor)
    singleOf(::SignalMonitor)
    singleOf(::HealthService)
}