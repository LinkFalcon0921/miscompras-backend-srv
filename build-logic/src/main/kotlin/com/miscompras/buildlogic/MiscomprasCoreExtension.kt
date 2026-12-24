package com.miscompras.buildlogic

import org.gradle.api.provider.Property

abstract class MiscomprasCoreExtension {
    abstract val group: Property<String>
    /** Same as `coreVersion` on gradle.properties*/
    abstract val version: Property<String>
    abstract val defaultVersion: Property<String>
    abstract val includeModels: Property<Boolean>
    abstract val includeContracts: Property<Boolean>
    abstract val includeDomain: Property<Boolean>
}
