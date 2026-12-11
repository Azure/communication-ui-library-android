// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.azure.android.communication.ui.calling.service.sdk

import com.azure.android.communication.calling.CallAgent
import com.azure.android.communication.calling.CallAgentOptions
import com.azure.android.communication.calling.CallClient
import com.azure.android.communication.calling.CallClientOptions
import com.azure.android.communication.calling.IncomingCall
import com.azure.android.communication.calling.IncomingCallListener
import com.azure.android.communication.calling.PropertyChangedListener
import com.azure.android.communication.calling.PushNotificationInfo
import com.azure.android.communication.calling.TelecomManagerOptions
import com.azure.android.communication.ui.calling.CallCompositeException
import com.azure.android.communication.ui.calling.DiagnosticConfig
import com.azure.android.communication.ui.calling.configuration.CallCompositeConfiguration
import com.azure.android.communication.ui.calling.logger.Logger
import com.azure.android.communication.ui.calling.models.CallCompositePushNotification
import com.azure.android.communication.ui.calling.models.CallCompositeTelecomManagerIntegrationMode
import com.azure.android.communication.ui.calling.models.buildCallCompositeIncomingCallCancelledEvent
import com.azure.android.communication.ui.calling.models.buildCallCompositeIncomingCallEvent
import com.azure.android.communication.ui.calling.service.sdk.ext.setTags
import java.util.concurrent.CompletableFuture

internal class CallingSDKInitializer(
    private val logger: Logger,
    private val callCompositeConfiguration: CallCompositeConfiguration
) {
    private var isDisposed = false
    private var isCreatingCallAgent = false
    private var callClientInternal: CallClient? = null
    private var callAgentCompletableFuture: CompletableFuture<CallAgent>? = null
    private var callClientCompletableFuture: CompletableFuture<CallClient>? = null
    private val callCompositeIncomingCallListener = IncomingCallListener {
        onIncomingCall(it)
    }
    private val onIncomingCallEnded = PropertyChangedListener { _ ->
        onIncomingCallCancelled()
    }
    private var incomingCall: IncomingCall? = null

    fun getIncomingCall(): IncomingCall? {
        return incomingCall
    }

    @Synchronized
    private fun isAnyCallActive(): Boolean {
        val future = callAgentCompletableFuture
        return !isDisposed && future?.isDone == true && !future.isCompletedExceptionally &&
            future.getNow(null)?.calls?.isNotEmpty() == true
    }

    fun registerPushNotification(
        deviceRegistrationToken: String
    ): CompletableFuture<Void> {
        val completableFuture: CompletableFuture<Void> =
            CompletableFuture<Void>()
        createCallAgent().whenComplete { callAgent, callAgentError ->
            synchronized(this) {
                if (isDisposed || callAgentError != null) {
                    completableFuture.completeExceptionally(
                        callAgentError ?: IllegalStateException("Calling SDK initializer is disposed")
                    )
                } else {
                    callAgent?.registerPushNotification(deviceRegistrationToken)?.whenComplete { result, exception ->
                        if (exception != null) {
                            completableFuture.completeExceptionally(exception)
                        }
                        completableFuture.complete(result)
                    }
                }
            }
        }
        return completableFuture
    }

    fun unregisterPushNotification(): CompletableFuture<Void> {
        val completableFuture: CompletableFuture<Void> =
            CompletableFuture<Void>()
        createCallAgent().whenComplete { callAgent, callAgentError ->
            synchronized(this) {
                if (isDisposed || callAgentError != null) {
                    completableFuture.completeExceptionally(
                        callAgentError ?: IllegalStateException("Calling SDK initializer is disposed")
                    )
                } else {
                    callAgent?.unregisterPushNotification()?.whenComplete { result, exception ->
                        if (exception != null) {
                            completableFuture.completeExceptionally(exception)
                        }
                        completableFuture.complete(result)
                    }
                }
            }
        }
        return completableFuture
    }

    @Synchronized
    fun setupCallClient(): CompletableFuture<CallClient>? {
        if (isDisposed) {
            return CompletableFuture<CallClient>().also {
                it.completeExceptionally(IllegalStateException("Calling SDK initializer is disposed"))
            }
        }
        if (callClientCompletableFuture == null ||
            callClientCompletableFuture!!.isCompletedExceptionally
        ) {
            callClientCompletableFuture = CompletableFuture<CallClient>()
            if (callClientInternal == null) {
                val callClientOptions = CallClientOptions().also {
                    it.setTags(DiagnosticConfig().tags, logger)
                }
                callClientInternal = CallClient(callClientOptions)
                callClientCompletableFuture?.complete(callClientInternal)
            }
        }

        return callClientCompletableFuture
    }

    @Synchronized
    fun createCallAgent(): CompletableFuture<CallAgent> {
        if (isDisposed) {
            return CompletableFuture<CallAgent>().also {
                it.completeExceptionally(IllegalStateException("Calling SDK initializer is disposed"))
            }
        }
        if (callAgentCompletableFuture == null ||
            (!isCreatingCallAgent && callAgentCompletableFuture!!.isCompletedExceptionally)
        ) {
            val result = CompletableFuture<CallAgent>()
            callAgentCompletableFuture = result
            val options = CallAgentOptions()
            callCompositeConfiguration.displayName?.let { options.displayName = it }
            callCompositeConfiguration.telecomManagerOptions?.let {
                if (it.telecomManagerIntegrationMode == CallCompositeTelecomManagerIntegrationMode.SDK_PROVIDED_TELECOM_MANAGER) {
                    options.telecomManagerOptions = TelecomManagerOptions(it.phoneAccountId)
                }
            }
            options.setDisableInternalPushForIncomingCall(callCompositeConfiguration.disableInternalPushForIncomingCall)

            try {
                setupCallClient()?.whenComplete { callClient, callAgentError ->
                    synchronized(this) {
                        if (isDisposed || callClient == null || callAgentError != null) {
                            result.completeExceptionally(
                                CallCompositeException(
                                    "Failed to create call agent",
                                    callAgentError ?: IllegalStateException("Calling SDK client is unavailable")
                                )
                            )
                        } else {
                            try {
                                isCreatingCallAgent = true
                                val pendingAgent = callClient.createCallAgent(
                                    callCompositeConfiguration.applicationContext,
                                    callCompositeConfiguration.credential,
                                    options
                                )
                                logger.info("creating call agent")
                                pendingAgent.whenComplete { callAgent, error ->
                                    synchronized(this) {
                                        isCreatingCallAgent = false
                                        if (error != null) {
                                            result.completeExceptionally(error)
                                        } else if (isDisposed) {
                                            callAgent?.dispose()
                                            result.completeExceptionally(
                                                IllegalStateException("Calling SDK initializer is disposed")
                                            )
                                        } else {
                                            callAgent.addOnIncomingCallListener(callCompositeIncomingCallListener)
                                            if (!result.complete(callAgent)) {
                                                callAgent.removeOnIncomingCallListener(callCompositeIncomingCallListener)
                                                callAgent.dispose()
                                            }
                                        }
                                        if (isDisposed) {
                                            cleanupResources()
                                        }
                                    }
                                }
                            } catch (error: Throwable) {
                                isCreatingCallAgent = false
                                result.completeExceptionally(error)
                                if (isDisposed) {
                                    cleanupResources()
                                }
                            }
                        }
                    }
                }
            } catch (error: Throwable) {
                result.completeExceptionally(error)
            }
            return result
        }

        return callAgentCompletableFuture!!
    }

    @Synchronized
    fun dispose() {
        if (isDisposed) {
            return
        }
        isDisposed = true
        logger.info("dispose")
        incomingCall?.removeOnCallEndedListener(onIncomingCallEnded)
        incomingCall = null
        // The native completion owns cleanup while creation is pending, even if a caller cancels its future.
        if (!isCreatingCallAgent) {
            val future = callAgentCompletableFuture
            if (future?.isDone == true && !future.isCompletedExceptionally) {
                val agent = future.getNow(null)
                agent?.removeOnIncomingCallListener(callCompositeIncomingCallListener)
                agent?.dispose()
            }
            cleanupResources()
        }
    }

    private fun cleanupResources() {
        callAgentCompletableFuture = null
        callClientInternal = null
        callClientCompletableFuture = null
    }

    fun rejectIncomingCall(callID: String): CompletableFuture<Void> {
        val completableFuture: CompletableFuture<Void> = CompletableFuture<Void>()
        if (incomingCall == null || incomingCall?.id != callID) {
            completableFuture.completeExceptionally(IllegalStateException("No incoming call to reject"))
        }
        incomingCall?.reject()?.whenComplete { result, exception ->
            if (exception != null) {
                completableFuture.completeExceptionally(exception)
            }
            incomingCall = null
            completableFuture.complete(result)
        }
        return completableFuture
    }

    fun handlePushNotification(pushNotification: CallCompositePushNotification): CompletableFuture<Void> {
        val completableFuture: CompletableFuture<Void> = CompletableFuture<Void>()
        if (pushNotification.notificationInfo == null) {
            completableFuture.completeExceptionally(IllegalArgumentException("Push notification info is null"))
        }
        if (isAnyCallActive()) {
            completableFuture.completeExceptionally(IllegalStateException("Currently UI is busy with an active call - only one call is supported"))
        }
        createCallAgent().whenComplete { callAgent, callAgentError ->
            synchronized(this) {
                if (isDisposed || callAgentError != null) {
                    completableFuture.completeExceptionally(
                        callAgentError ?: IllegalStateException("Calling SDK initializer is disposed")
                    )
                } else {
                    val pushNotificationInfo = PushNotificationInfo.fromMap(pushNotification.notificationInfo)
                    callAgent?.handlePushNotification(pushNotificationInfo)?.whenComplete { result, exception ->
                        if (exception != null) {
                            completableFuture.completeExceptionally(exception)
                        }
                        completableFuture.complete(result)
                    }
                }
            }
        }
        return completableFuture
    }

    @Synchronized
    private fun onIncomingCall(incomingCall: IncomingCall?) {
        if (isDisposed) {
            return
        }
        if (isAnyCallActive()) {
            logger.info("Currently UI Library is busy with an active call - only one call is supported")
            return
        }
        logger.info("Incoming call received")
        try {
            incomingCall?.let {
                this.incomingCall = incomingCall
                it.addOnCallEndedListener(onIncomingCallEnded)
                notifyHandlerForIncomingCall(it)
            }
        } catch (e: Exception) {
            logger.error("Error while handling incoming call", e)
        }
    }

    private fun notifyHandlerForIncomingCall(incomingCall: IncomingCall) {
        try {
            callCompositeConfiguration.callCompositeEventsHandler.getOnIncomingCallHandlers().forEach {
                it.handle(
                    buildCallCompositeIncomingCallEvent(
                        incomingCall.id,
                        incomingCall.callerInfo.displayName,
                        incomingCall.callerInfo.identifier
                    )
                )
            }
        } catch (e: Exception) {
            logger.error("Error while notifying incoming call", e)
        }
    }

    @Synchronized
    private fun onIncomingCallCancelled() {
        if (isDisposed) {
            return
        }
        logger.info("Incoming call cancelled")
        incomingCall?.let { incomingCall ->
            incomingCall.callEndReason?.let { callEndReason ->
                callCompositeConfiguration.callCompositeEventsHandler.getOnIncomingCallCancelledHandlers().forEach {
                    it.handle(
                        buildCallCompositeIncomingCallCancelledEvent(
                            callEndReason.code,
                            callEndReason.subcode,
                            incomingCall.id
                        )
                    )
                }
            }
        }
        incomingCall?.removeOnCallEndedListener(onIncomingCallEnded)
        incomingCall = null
    }
}
