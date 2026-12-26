package com.miscompras.backend.di

import com.miscompras.backend.errors.DefaultErrorHandlerChainFactory
import com.miscompras.backend.errors.ErrorHandlerChainFactory
import com.miscompras.backend.errors.ErrorHandlingContext
import com.miscompras.backend.errors.ErrorHandlingOutcome
import com.miscompras.core.contracts.ErrorHandlerChainLink
import org.koin.dsl.module

val errorHandlingModule =
    module {
        single<ErrorHandlerChainFactory> { DefaultErrorHandlerChainFactory() }
        single<ErrorHandlerChainLink<ErrorHandlingContext, ErrorHandlingOutcome>> {
            get<ErrorHandlerChainFactory>().create()
        }
    }
