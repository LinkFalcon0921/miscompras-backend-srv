plugins {
    `kotlin-dsl`
}

kotlin {
    jvmToolchain(21)
}

gradlePlugin {
    plugins {
        register("miscomprasCoreRepositories") {
            id = "com.miscompras.core.repositories"
            implementationClass = "com.miscompras.buildlogic.MiscomprasCoreRepositoriesPlugin"
        }
        register("miscomprasCoreConsumer") {
            id = "com.miscompras.core.consumer"
            implementationClass = "com.miscompras.buildlogic.MiscomprasCoreConsumerPlugin"
        }
    }
}
