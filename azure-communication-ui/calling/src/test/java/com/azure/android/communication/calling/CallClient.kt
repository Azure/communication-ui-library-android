// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.azure.android.communication.calling

import android.content.Context
import com.azure.android.communication.common.CommunicationTokenCredential
import java9.util.concurrent.CompletableFuture

// Avoid the SDK's Android native-library static initializer in JVM tests. All methods are mocked.
internal class CallClient(options: CallClientOptions) {
    companion object {
        @JvmStatic
        fun loadNativeLibraries() = Unit
    }

    fun createCallAgent(
        context: Context,
        credential: CommunicationTokenCredential,
        options: CallAgentOptions
    ): CompletableFuture<CallAgent> = error("Mock createCallAgent in JVM tests")

    fun getDeviceManager(context: Context): CompletableFuture<DeviceManager> =
        error("Mock getDeviceManager in JVM tests")

    val debugInfo: CallDebugInfo
        get() = error("Mock debugInfo in JVM tests")
}
