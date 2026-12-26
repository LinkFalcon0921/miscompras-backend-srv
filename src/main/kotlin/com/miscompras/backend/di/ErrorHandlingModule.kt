package com.miscompras.backend.di

import com.miscompras.backend.errors.DefaultErrorHandlerChainFactory
import com.miscompras.backend.errors.ErrorHandlerChainFactory
import com.miscompras.backend.errors.ErrorHandlingContext
import com.miscompras.backend.errors.ErrorHandlingOutcome
import com.miscompras.backend.flags.FlagQualifiers
import com.miscompras.backend.infrastructure.db.repositories.SqlExceptionMapper
import com.miscompras.core.contracts.ErrorHandlerChainLink
import com.miscompras.core.contracts.StandardErrorResponse
import org.koin.core.qualifier.named
import org.koin.dsl.module

val errorHandlingModule =
    module {
        single<ErrorHandlerChainFactory> {
            DefaultErrorHandlerChainFactory(
                sqlExceptionMapper = get<SqlExceptionMapper>(),
                flagErrorLink =
                    get<ErrorHandlerChainLink<ErrorHandlingContext, StandardErrorResponse>>(
                        named(FlagQualifiers.FLAG_ACCESS_ERROR_LINK),
                    ),
            )
        }
        single<ErrorHandlerChainLink<ErrorHandlingContext, ErrorHandlingOutcome>> {
            get<ErrorHandlerChainFactory>().create()
        }
    }
