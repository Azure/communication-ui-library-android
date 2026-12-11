// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.azure.android.communication.ui.calling.service.sdk

import android.content.Context
import com.azure.android.communication.calling.CallAgent
import com.azure.android.communication.calling.CallAgentOptions
import com.azure.android.communication.calling.CallClient
import com.azure.android.communication.calling.CallClientOptions
import com.azure.android.communication.calling.CallDiagnosticsOptions
import com.azure.android.communication.common.CommunicationTokenCredential
import com.azure.android.communication.ui.calling.configuration.CallCompositeConfiguration
import com.azure.android.communication.ui.calling.logger.Logger
import com.azure.android.communication.ui.calling.models.CallCompositePushNotification
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.mockito.MockedConstruction
import org.mockito.Mockito.mockConstruction
import org.mockito.kotlin.any
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.spy
import org.mockito.kotlin.whenever
import java9.util.concurrent.CompletableFuture as SDKFuture

internal class CallingSDKInitializerUnitTests {
    private lateinit var agentOptions: MockedConstruction<CallAgentOptions>
    private lateinit var clientOptions: MockedConstruction<CallClientOptions>
    private val configuration = CallCompositeConfiguration().apply {
        applicationContext = mock<Context>()
        credential = mock<CommunicationTokenCredential>()
    }

    @Before
    fun setup() {
        agentOptions = mockConstruction(CallAgentOptions::class.java)
        val diagnostics = mock<CallDiagnosticsOptions>()
        whenever(diagnostics.tags).thenReturn(emptyList())
        clientOptions = mockConstruction(CallClientOptions::class.java) { options, _ ->
            whenever(options.diagnostics).thenReturn(diagnostics)
        }
    }

    @After
    fun tearDown() {
        clientOptions.close()
        agentOptions.close()
    }

    @Test
    fun dispose_whileAgentCreationPending_returnsWithoutWaitingAndDisposesLateAgent() {
        val pendingAgent = SDKFuture<CallAgent>()
        val agent = mock<CallAgent>()
        mockConstruction(CallClient::class.java) { client, _ ->
            whenever(client.createCallAgent(any(), any(), any())).thenReturn(pendingAgent)
        }.use {
            val initializer = CallingSDKInitializer(mock<Logger>(), configuration)
            val result = initializer.createCallAgent()
            val disposal = CompletableFuture.runAsync { initializer.dispose() }

            try {
                disposal.get(1, TimeUnit.SECONDS)
                verify(agent, never()).dispose()
            } finally {
                pendingAgent.complete(agent)
                disposal.get(1, TimeUnit.SECONDS)
            }

            initializer.dispose()
            assertTrue(result.isCompletedExceptionally)
            verify(agent, never()).addOnIncomingCallListener(any())
            verify(agent, times(1)).dispose()
        }
    }

    @Test
    fun dispose_afterSetup_removesListenerBeforeDisposingAgentOnce() {
        val agent = mock<CallAgent>()
        mockConstruction(CallClient::class.java) { client, _ ->
            whenever(client.createCallAgent(any(), any(), any()))
                .thenReturn(SDKFuture.completedFuture(agent))
        }.use {
            val initializer = CallingSDKInitializer(mock<Logger>(), configuration)
            assertSame(agent, initializer.createCallAgent().get())

            initializer.dispose()
            initializer.dispose()

            inOrder(agent) {
                verify(agent).addOnIncomingCallListener(any())
                verify(agent).removeOnIncomingCallListener(any())
                verify(agent).dispose()
            }
            verify(agent, times(1)).dispose()
        }
    }

    @Test
    fun dispose_afterCreationFails_doesNotThrowOrRetry() {
        val pendingAgent = SDKFuture<CallAgent>()
        mockConstruction(CallClient::class.java) { client, _ ->
            whenever(client.createCallAgent(any(), any(), any())).thenReturn(pendingAgent)
        }.use { clients ->
            val initializer = CallingSDKInitializer(mock<Logger>(), configuration)
            val result = initializer.createCallAgent()
            pendingAgent.completeExceptionally(IllegalStateException("Creation failed"))

            initializer.dispose()

            assertTrue(result.isCompletedExceptionally)
            assertTrue(initializer.createCallAgent().isCompletedExceptionally)
            verify(clients.constructed().single(), times(1)).createCallAgent(any(), any(), any())
        }
    }

    @Test
    fun createCallAgent_afterDispose_doesNotCreateClient() {
        mockConstruction(CallClient::class.java).use { clients ->
            val initializer = CallingSDKInitializer(mock<Logger>(), configuration)
            initializer.dispose()

            assertTrue(initializer.createCallAgent().isCompletedExceptionally)
            assertTrue(initializer.setupCallClient()!!.isCompletedExceptionally)
            assertTrue(clients.constructed().isEmpty())
        }
    }

    @Test
    fun createCallAgent_whilePending_reusesCreation() {
        val pendingAgent = SDKFuture<CallAgent>()
        mockConstruction(CallClient::class.java) { client, _ ->
            whenever(client.createCallAgent(any(), any(), any())).thenReturn(pendingAgent)
        }.use { clients ->
            val initializer = CallingSDKInitializer(mock<Logger>(), configuration)
            val first = initializer.createCallAgent()

            assertSame(first, initializer.createCallAgent())
            pendingAgent.complete(mock<CallAgent>())

            verify(clients.constructed().single(), times(1)).createCallAgent(any(), any(), any())
        }
    }

    @Test
    fun dispose_beforeClientCompletes_doesNotCreateAgent() {
        val pendingClient = CompletableFuture<CallClient>()
        val client = mock<CallClient>()
        val initializer = spy(CallingSDKInitializer(mock<Logger>(), configuration))
        doReturn(pendingClient).whenever(initializer).setupCallClient()
        val result = initializer.createCallAgent()

        val disposal = CompletableFuture.runAsync { initializer.dispose() }
        try {
            disposal.get(1, TimeUnit.SECONDS)
        } finally {
            pendingClient.complete(client)
            result.completeExceptionally(IllegalStateException("Test cleanup"))
            disposal.handle { _, _ -> null }.get(1, TimeUnit.SECONDS)
        }

        assertTrue(result.isCompletedExceptionally)
        verify(client, never()).createCallAgent(any(), any(), any())
    }

    @Test
    fun createCallAgent_whenClientFails_completesExceptionally() {
        val pendingClient = CompletableFuture<CallClient>()
        val initializer = spy(CallingSDKInitializer(mock<Logger>(), configuration))
        doReturn(pendingClient).whenever(initializer).setupCallClient()
        val result = initializer.createCallAgent()

        pendingClient.completeExceptionally(IllegalStateException("Client setup failed"))

        assertTrue(result.isCompletedExceptionally)
        initializer.dispose()
    }

    @Test
    fun createCallAgent_whenClientIsNull_completesExceptionally() {
        val pendingClient = CompletableFuture<CallClient>()
        val initializer = spy(CallingSDKInitializer(mock<Logger>(), configuration))
        doReturn(pendingClient).whenever(initializer).setupCallClient()
        val result = initializer.createCallAgent()

        pendingClient.complete(null)

        assertTrue(result.isCompletedExceptionally)
        initializer.dispose()
    }

    @Test
    fun dispose_whilePushOperationsWaitForAgent_doesNotUseLateAgent() {
        val pendingAgent = SDKFuture<CallAgent>()
        val agent = mock<CallAgent>()
        val notification = mock<CallCompositePushNotification>()
        whenever(notification.notificationInfo).thenReturn(emptyMap())
        mockConstruction(CallClient::class.java) { client, _ ->
            whenever(client.createCallAgent(any(), any(), any())).thenReturn(pendingAgent)
        }.use {
            val initializer = CallingSDKInitializer(mock<Logger>(), configuration)
            val registration = initializer.registerPushNotification("test-registration")
            val unregistration = initializer.unregisterPushNotification()
            val handling = CompletableFuture.supplyAsync { initializer.handlePushNotification(notification) }

            val disposal = CompletableFuture.runAsync { initializer.dispose() }
            try {
                disposal.get(1, TimeUnit.SECONDS)
            } finally {
                pendingAgent.complete(agent)
                disposal.get(1, TimeUnit.SECONDS)
            }

            assertTrue(registration.isCompletedExceptionally)
            assertTrue(unregistration.isCompletedExceptionally)
            assertTrue(handling.get(1, TimeUnit.SECONDS).isCompletedExceptionally)
            verify(agent, never()).registerPushNotification(any())
            verify(agent, never()).unregisterPushNotification()
            verify(agent, never()).handlePushNotification(any())
            verify(agent, times(1)).dispose()
        }
    }

    @Test
    fun dispose_afterCallerCancelsPendingCreation_disposesLateAgentOnce() {
        val pendingAgent = SDKFuture<CallAgent>()
        val agent = mock<CallAgent>()
        mockConstruction(CallClient::class.java) { client, _ ->
            whenever(client.createCallAgent(any(), any(), any())).thenReturn(pendingAgent)
        }.use {
            val initializer = CallingSDKInitializer(mock<Logger>(), configuration)
            initializer.createCallAgent().cancel(false)

            initializer.dispose()
            pendingAgent.complete(agent)

            verify(agent, never()).addOnIncomingCallListener(any())
            verify(agent, times(1)).dispose()
        }
    }
}
