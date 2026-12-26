package com.miscompras.backend.config

import ch.qos.logback.classic.AsyncAppender
import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.LoggerContext
import ch.qos.logback.classic.encoder.JsonEncoder
import ch.qos.logback.classic.encoder.PatternLayoutEncoder
import ch.qos.logback.classic.joran.JoranConfigurator
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.classic.spi.LoggingEvent
import ch.qos.logback.core.ConsoleAppender
import ch.qos.logback.core.status.Status
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import org.slf4j.Logger as Slf4jLogger

class LogbackConfigurationSpec :
    DescribeSpec({
        fun loadLogbackResource(
            resourceName: String,
            properties: Map<String, String> = emptyMap(),
        ): LoggerContext {
            val context = LoggerContext()
            properties.forEach { (k, v) -> context.putProperty(k, v) }
            val configurator = JoranConfigurator()
            configurator.context = context
            val url =
                requireNotNull(Thread.currentThread().contextClassLoader.getResource(resourceName)) {
                    "Expected logback resource '$resourceName' on classpath."
                }
            configurator.doConfigure(url)
            return context
        }

        describe("Logback XML configurations (logback.xml & logback-prod.xml)") {
            it("loads logback.xml cleanly with zero warnings, AsyncAppender -> STDOUT PatternLayoutEncoder, and DEBUG default") {
                val context = loadLogbackResource("logback.xml")
                try {
                    val problems =
                        context.statusManager.copyOfStatusList.filter { it.level >= Status.WARN }
                    problems.shouldBeEmpty()

                    val root = context.getLogger(Slf4jLogger.ROOT_LOGGER_NAME)
                    root.level shouldBe Level.DEBUG
                    val asyncAppender = root.getAppender("ASYNC_STDOUT").shouldBeInstanceOf<AsyncAppender>()
                    asyncAppender.queueSize shouldBe 1024
                    asyncAppender.isIncludeCallerData.shouldBeFalse()
                    val stdout = asyncAppender.getAppender("STDOUT").shouldBeInstanceOf<ConsoleAppender<ILoggingEvent>>()
                    stdout.encoder.shouldBeInstanceOf<PatternLayoutEncoder>()
                } finally {
                    context.stop()
                }
            }

            it("loads logback-prod.xml cleanly with INFO default, neverBlock AsyncAppender, and native JsonEncoder preserving MDC") {
                val context = loadLogbackResource("logback-prod.xml")
                try {
                    val problems =
                        context.statusManager.copyOfStatusList.filter { it.level >= Status.WARN }
                    problems.shouldBeEmpty()

                    val root = context.getLogger(Slf4jLogger.ROOT_LOGGER_NAME)
                    root.level shouldBe Level.INFO
                    val asyncAppender = root.getAppender("ASYNC_STDOUT").shouldBeInstanceOf<AsyncAppender>()
                    asyncAppender.queueSize shouldBe 1024
                    asyncAppender.isIncludeCallerData.shouldBeFalse()
                    asyncAppender.isNeverBlock.shouldBeTrue()
                    val stdout = asyncAppender.getAppender("STDOUT").shouldBeInstanceOf<ConsoleAppender<ILoggingEvent>>()
                    val encoder = stdout.encoder.shouldBeInstanceOf<JsonEncoder>()

                    val logger = context.getLogger("com.miscompras.test") as Logger
                    val event =
                        LoggingEvent(
                            Logger.FQCN,
                            logger,
                            Level.INFO,
                            "line1\nforged-line2",
                            null,
                            null,
                        ).apply {
                            mdcPropertyMap = mapOf("requestId" to "req-json-1")
                            prepareForDeferredProcessing()
                        }
                    val encoded = encoder.encode(event).decodeToString().trim()
                    encoded.shouldNotBeNull()
                    encoded shouldContain """"formattedMessage":"line1\nforged-line2""""
                    encoded shouldContain """"requestId":"req-json-1""""
                    encoded shouldNotContain "\n"
                } finally {
                    context.stop()
                }
            }

            it("honors explicit LOG_LEVEL=DEBUG override when running logback-prod.xml locally") {
                val context =
                    loadLogbackResource(
                        resourceName = "logback-prod.xml",
                        properties = mapOf("LOG_LEVEL" to "DEBUG"),
                    )
                try {
                    val problems =
                        context.statusManager.copyOfStatusList.filter { it.level >= Status.WARN }
                    problems.shouldBeEmpty()

                    val root = context.getLogger(Slf4jLogger.ROOT_LOGGER_NAME)
                    root.level shouldBe Level.DEBUG
                } finally {
                    context.stop()
                }
            }
        }
    })
