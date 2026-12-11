package eco.algorand.seedvault

import com.facebook.react.BaseReactPackage
import com.facebook.react.bridge.NativeModule
import com.facebook.react.bridge.ReactApplicationContext
import com.facebook.react.module.model.ReactModuleInfo
import com.facebook.react.module.model.ReactModuleInfoProvider

class SeedVaultServicePackage : BaseReactPackage() {
    override fun getModule(name: String, reactContext: ReactApplicationContext): NativeModule? =
        when (name) {
            AlgorandSeedVaultServiceModule.NAME -> AlgorandSeedVaultServiceModule(reactContext)
            SolanaSeedVaultServiceModule.NAME -> SolanaSeedVaultServiceModule(reactContext)
            else -> null
        }

    override fun getReactModuleInfoProvider(): ReactModuleInfoProvider =
        ReactModuleInfoProvider {
            mapOf(
                AlgorandSeedVaultServiceModule.NAME to moduleInfo(
                    AlgorandSeedVaultServiceModule.NAME,
                    AlgorandSeedVaultServiceModule::class.java.name,
                ),
                SolanaSeedVaultServiceModule.NAME to moduleInfo(
                    SolanaSeedVaultServiceModule.NAME,
                    SolanaSeedVaultServiceModule::class.java.name,
                ),
            )
        }

    private fun moduleInfo(name: String, className: String) =
        ReactModuleInfo(name, className, false, false, false, true)
}
