package com.miscompras.backend.integration

import org.testcontainers.containers.GenericContainer
import org.testcontainers.containers.wait.strategy.Wait
import org.testcontainers.postgresql.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName

/**
 * Shared Testcontainers 2.0.5 lifecycle helper providing `postgres:16-alpine` and
 * `valkey/valkey:8-alpine` containers for Docker-backed integration tests.
 */
object IntegrationContainersSupport {
    private val postgresImage = DockerImageName.parse("postgres:16-alpine")
    private val valkeyImage = DockerImageName.parse("valkey/valkey:8-alpine")

    fun createPostgresContainer(): PostgreSQLContainer =
        PostgreSQLContainer(postgresImage)
            .withDatabaseName("miscompras_test")
            .withUsername("miscompras")
            .withPassword("miscompras_test_pass")

    fun createValkeyContainer(): GenericContainer<*> =
        GenericContainer(valkeyImage)
            .withExposedPorts(6379)
            .withCommand("valkey-server", "--save", "", "--appendonly", "no")
            .waitingFor(Wait.forListeningPort())

    fun GenericContainer<*>.valkeyUri(): String = "redis://$host:${getMappedPort(6379)}/0"
}
