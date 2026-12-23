// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.azure.android.communication.ui.calling.service.sdk

import android.content.Context
import com.azure.android.communication.calling.AcceptCallOptions
import com.azure.android.communication.calling.Call
import com.azure.android.communication.calling.CallAgent
import com.azure.android.communication.calling.CallClient
import com.azure.android.communication.calling.DeviceManager
import com.azure.android.communication.calling.IncomingCall
import com.azure.android.communication.calling.OutgoingAudioOptions
import com.azure.android.communication.ui.calling.configuration.CallConfiguration
import com.azure.android.communication.ui.calling.configuration.CallType
import com.azure.android.communication.ui.calling.redux.state.AudioState
import com.azure.android.communication.ui.calling.redux.state.CameraState
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mockConstruction
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import java9.util.concurrent.CompletableFuture as SDKFuture

internal class CallingSDKWrapperUnitTests {
    private val context = mock<Context>()
    private val initializer = mock<CallingSDKInitializer>()
    private val events = mock<CallingSDKEventHandler>()
    private val config = mock<CallConfiguration>()
    private val wrapper = CallingSDKWrapper(context, events, config, null, initializer)

    @Test
    fun dispose_beforeClientCompletes_doesNotStartSDKCreation() {
        val pendingClient = CompletableFuture<CallClient>()
        val client = mock<CallClient>()
        whenever(initializer.setupCallClient()).thenReturn(pendingClient)
        val result = wrapper.setupCall()

        wrapper.dispose()
        pendingClient.complete(client)

        assertTrue(result.isCompletedExceptionally)
        verifyNoInteractions(client)
        verify(initializer, never()).createCallAgent()
    }

    @Test
    fun dispose_whileAgentCreationPending_doesNotJoinWithLateAgent() {
        val pendingAgent = CompletableFuture<CallAgent>()
        val agent = mock<CallAgent>()
        whenever(initializer.createCallAgent()).thenReturn(pendingAgent)
        mockConstruction(OutgoingAudioOptions::class.java).use { options ->
            val result = wrapper.startCall(mock<CameraState>(), mock<AudioState>())

            wrapper.dispose()
            pendingAgent.complete(agent)

            assertTrue(result.isCompletedExceptionally)
            assertTrue(options.constructed().isEmpty())
            verifyNoInteractions(agent)
        }
    }

    @Test
    fun dispose_whileIncomingAcceptPending_returnsWithoutWaitingAndIgnoresLateCall() {
        val acceptance = SDKFuture<Call>()
        val accepting = CountDownLatch(1)
        val call = mock<Call>()
        val start = CompletableFuture.supplyAsync {
            startIncomingCall(acceptance) { accepting.countDown() }
        }

        try {
            assertTrue(accepting.await(5, TimeUnit.SECONDS))
            CompletableFuture.runAsync { wrapper.dispose() }.get(1, TimeUnit.SECONDS)
            verify(events).dispose()
        } finally {
            acceptance.complete(call)
        }

        assertTrue(start.get(1, TimeUnit.SECONDS).isCompletedExceptionally)
        verify(events, never()).onCallCreated(any(), any())
        verifyNoInteractions(call)
    }

    @Test
    fun startCall_whenIncomingAcceptSucceeds_publishesCallOnlyAfterAcceptance() {
        val acceptance = SDKFuture<Call>()
        val call = mock<Call>()
        val start = CompletableFuture.supplyAsync { startIncomingCall(acceptance) }

        val result = try {
            val pending = start.get(5, TimeUnit.SECONDS)
            assertFalse(pending.isDone)
            verifyNoInteractions(events)
            pending
        } finally {
            acceptance.complete(call)
        }

        result.get(1, TimeUnit.SECONDS)
        verify(events).onCallCreated(call, CallType.ONE_TO_ONE_INCOMING)
    }

    @Test
    fun startCall_whenIncomingAcceptFails_propagatesFailureWithoutPublishingCall() {
        val acceptance = SDKFuture<Call>()
        val error = IllegalStateException("Acceptance failed")
        acceptance.completeExceptionally(error)

        val result = startIncomingCall(acceptance)

        val failure = assertThrows(ExecutionException::class.java) { result.get(1, TimeUnit.SECONDS) }
        assertSame(error, failure.cause)
        verifyNoInteractions(events)
    }

    private fun startIncomingCall(acceptance: SDKFuture<Call>, onAccept: () -> Unit = {}): CompletableFuture<Void> {
        val incoming = mock<IncomingCall>()
        whenever(config.callType).thenReturn(CallType.ONE_TO_ONE_INCOMING)
        whenever(config.incomingCallId).thenReturn("incoming")
        whenever(incoming.id).thenReturn("incoming")
        whenever(initializer.getIncomingCall()).thenReturn(incoming)
        whenever(initializer.createCallAgent()).thenReturn(CompletableFuture.completedFuture(mock()))
        whenever(incoming.accept(any(), any())).thenAnswer {
            onAccept()
            acceptance
        }
        mockConstruction(OutgoingAudioOptions::class.java).use {
            mockConstruction(AcceptCallOptions::class.java).use {
                return wrapper.startCall(mock(), mock())
            }
        }
    }

    @Test
    fun dispose_whileDeviceCreationPending_doesNotCreateVideoOrAttachListeners() {
        val client = mock<CallClient>()
        val deviceManager = mock<DeviceManager>()
        val pendingDeviceManager = SDKFuture<DeviceManager>()
        val readyClient = CompletableFuture<CallClient>()
        readyClient.complete(client)
        whenever(initializer.setupCallClient()).thenReturn(readyClient)
        whenever(initializer.createCallAgent()).thenReturn(CompletableFuture.completedFuture(mock()))
        whenever(client.getDeviceManager(context)).thenReturn(pendingDeviceManager)
        val setup = wrapper.setupCall()
        val video = wrapper.getLocalVideoStream()

        wrapper.dispose()
        pendingDeviceManager.complete(deviceManager)

        assertTrue(setup.isCompletedExceptionally)
        assertTrue(video.isCompletedExceptionally)
        verify(deviceManager, never()).addOnCamerasUpdatedListener(any())
    }

    @Test
    fun dispose_afterSetup_stopsEventsOnceAndRejectsFurtherSetup() {
        val client = mock<CallClient>()
        val readyClient = CompletableFuture<CallClient>()
        readyClient.complete(client)
        whenever(initializer.setupCallClient()).thenReturn(readyClient)
        whenever(initializer.createCallAgent()).thenReturn(CompletableFuture.completedFuture(mock()))
        whenever(client.getDeviceManager(context)).thenReturn(SDKFuture.completedFuture(mock()))
        wrapper.setupCall().get()

        wrapper.dispose()
        wrapper.dispose()

        assertTrue(wrapper.setupCall().isCompletedExceptionally)
        verify(events, times(1)).dispose()
        verify(initializer, times(1)).setupCallClient()
    }

    @Test
    fun setupCall_afterDispose_doesNotTouchInitializer() {
        wrapper.dispose()

        assertTrue(wrapper.setupCall().isCompletedExceptionally)
        verifyNoInteractions(initializer)
    }
}
