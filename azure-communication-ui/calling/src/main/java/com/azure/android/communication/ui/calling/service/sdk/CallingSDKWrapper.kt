// Copyright (c) Microsoft Corporation. All rights reserved.
// Licensed under the MIT License.

package com.azure.android.communication.ui.calling.service.sdk

import android.content.Context
import com.azure.android.communication.calling.AcceptCallOptions
import com.azure.android.communication.calling.Call
import com.azure.android.communication.calling.CallAgent
import com.azure.android.communication.calling.CallClient
import com.azure.android.communication.calling.CallingCommunicationException
import com.azure.android.communication.calling.CameraFacing
import com.azure.android.communication.calling.CapabilitiesCallFeature
import com.azure.android.communication.calling.DeviceManager
import com.azure.android.communication.calling.Features
import com.azure.android.communication.calling.GroupCallLocator
import com.azure.android.communication.calling.HangUpOptions
import com.azure.android.communication.calling.JoinCallOptions
import com.azure.android.communication.calling.JoinMeetingLocator
import com.azure.android.communication.calling.OutgoingAudioOptions
import com.azure.android.communication.calling.OutgoingVideoOptions
import com.azure.android.communication.calling.RoomCallLocator
import com.azure.android.communication.calling.StartCallOptions
import com.azure.android.communication.calling.StartCaptionsOptions
import com.azure.android.communication.calling.TeamsCaptions
import com.azure.android.communication.calling.TeamsMeetingIdLocator
import com.azure.android.communication.calling.TeamsMeetingLinkLocator
import com.azure.android.communication.calling.VideoDevicesUpdatedListener
import com.azure.android.communication.ui.calling.CallCompositeException
import com.azure.android.communication.ui.calling.configuration.CallConfiguration
import com.azure.android.communication.ui.calling.configuration.CallType
import com.azure.android.communication.ui.calling.logger.Logger
import com.azure.android.communication.ui.calling.models.CallCompositeCaptionsOptions
import com.azure.android.communication.ui.calling.models.CallCompositeLobbyErrorCode
import com.azure.android.communication.ui.calling.models.ParticipantCapabilityType
import com.azure.android.communication.ui.calling.models.ParticipantInfoModel
import com.azure.android.communication.ui.calling.redux.state.AudioOperationalStatus
import com.azure.android.communication.ui.calling.redux.state.AudioState
import com.azure.android.communication.ui.calling.redux.state.CameraDeviceSelectionStatus
import com.azure.android.communication.ui.calling.redux.state.CameraOperationalStatus
import com.azure.android.communication.ui.calling.redux.state.CameraState
import com.azure.android.communication.ui.calling.utilities.isAndroidTV
import com.azure.android.communication.ui.calling.utilities.toJavaUtil
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
/*  <CALL_START_TIME>
import kotlinx.coroutines.flow.SharedFlow
</CALL_START_TIME> */
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.util.Collections
/*  <CALL_START_TIME>
import java.util.Date
</CALL_START_TIME> */
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicBoolean
import com.azure.android.communication.calling.LocalVideoStream as NativeLocalVideoStream

internal class CallingSDKWrapper(
    private val context: Context,
    private val callingSDKEventHandler: CallingSDKEventHandler,
    private val callConfigInjected: CallConfiguration?,
    private val logger: Logger? = null,
    private val callingSDKInitializer: CallingSDKInitializer,
    private val compositeCaptionsOptions: CallCompositeCaptionsOptions? = null,
    /* <END_CALL_FOR_ALL>
    private val isOnCallEndTerminateForAll: Boolean = false,
    </END_CALL_FOR_ALL> */
) : CallingSDK {
    private val isDisposed = AtomicBoolean(false)
    private var setupStarted = false
    private val setupFinished = CompletableFuture<Void>()
    private var nullableCall: Call? = null
    private var callClient: CallClient? = null

    private var deviceManagerCompletableFuture: CompletableFuture<DeviceManager>? = null
    private var localVideoStreamCompletableFuture: CompletableFuture<LocalVideoStream>? = null
    private var endCallCompletableFuture: CompletableFuture<Void>? = null
    private var camerasInitializedCompletableFuture: CompletableFuture<Void>? = null
    private val setupCallCompletableFuture: CompletableFuture<Void> = CompletableFuture()

    private var videoDevicesUpdatedListener: VideoDevicesUpdatedListener? = null
    private var camerasCountStateFlow = MutableStateFlow(0)

    private val callConfig: CallConfiguration
        get() {
            try {
                return callConfigInjected!!
            } catch (ex: Exception) {
                throw CallCompositeException(
                    "Call configurations are not set",
                    IllegalStateException()
                )
            }
        }

    private val call: Call
        get() {
            try {
                return nullableCall!!
            } catch (ex: Exception) {
                throw CallCompositeException("Call is not started", IllegalStateException())
            }
        }

    /*  <CALL_START_TIME>
    override fun getCallStartTimeSharedFlow(): SharedFlow<Date> {
        return callingSDKEventHandler.getCallStartTimeSharedFlow()
    }
    </CALL_START_TIME> */

    override fun getRemoteParticipantsMap(): Map<String, RemoteParticipant> =
        callingSDKEventHandler.getRemoteParticipantsMap().mapValues { it.value.into() }

    override fun getCamerasCountStateFlow() = camerasCountStateFlow

    override fun getCallingStateWrapperSharedFlow() =
        callingSDKEventHandler.getCallingStateWrapperSharedFlow()

    override fun getCallIdStateFlow(): StateFlow<String?> = callingSDKEventHandler.getCallIdStateFlow()

    override fun getLocalParticipantRoleSharedFlow() =
        callingSDKEventHandler.getCallParticipantRoleSharedFlow()

    override fun getTotalRemoteParticipantCountSharedFlow() = callingSDKEventHandler.getTotalRemoteParticipantCountSharedFlow()

    override fun getCapabilitiesChangedEventSharedFlow() =
        callingSDKEventHandler.getCallCapabilitiesEventSharedFlow()

    override fun getIsMutedSharedFlow() = callingSDKEventHandler.getIsMutedSharedFlow()

    override fun getIsRecordingSharedFlow() = callingSDKEventHandler.getIsRecordingSharedFlow()

    override fun getIsTranscribingSharedFlow() =
        callingSDKEventHandler.getIsTranscribingSharedFlow()

    //region Call Diagnostics
    override fun getNetworkQualityCallDiagnosticSharedFlow() =
        callingSDKEventHandler.getNetworkQualityCallDiagnosticsSharedFlow()

    override fun getNetworkCallDiagnosticSharedFlow() =
        callingSDKEventHandler.getNetworkCallDiagnosticsSharedFlow()

    override fun getMediaCallDiagnosticSharedFlow() =
        callingSDKEventHandler.getMediaCallDiagnosticsSharedFlow()

    override fun getLogFiles(): List<File> {
        return callClient?.debugInfo?.supportFiles ?: Collections.emptyList()
    }

    override fun getRttSharedFlow() = callingSDKEventHandler.getRttTextSharedFlow()

    override fun sendRttMessage(message: String, isFinalized: Boolean) {
        val rttFeature = call.feature(Features.REAL_TIME_TEXT)
        rttFeature.send(message, isFinalized)
    }

    //endregion
    override fun getDominantSpeakersSharedFlow() =
        callingSDKEventHandler.getDominantSpeakersSharedFlow()

    override fun getRemoteParticipantInfoModelSharedFlow(): Flow<Map<String, ParticipantInfoModel>> =
        callingSDKEventHandler.getRemoteParticipantInfoModelFlow()

    override fun hold(): CompletableFuture<Void> {
        val completableFuture = CompletableFuture<Void>()

        try {
            val call = this.call
            call.hold().whenComplete { _, error ->
                if (error != null) {
                    completableFuture.completeExceptionally(error)
                } else {
                    completableFuture.complete(null)
                }
            }
        } catch (e: Exception) {
            // We can't access the call currently, return a no-op and exit
            completableFuture.completeExceptionally(e)
        }

        return completableFuture
    }

    override fun resume(): CompletableFuture<Void> {
        val completableFuture = CompletableFuture<Void>()

        try {
            val call = this.call
            call.resume().whenComplete { _, error ->
                if (error != null) {
                    completableFuture.completeExceptionally(error)
                } else {
                    completableFuture.complete(null)
                }
            }
        } catch (e: Exception) {
            // We can't access the call currently, return a no-op and exit
            completableFuture.completeExceptionally(e)
        }

        return completableFuture
    }

    override fun endCall(): CompletableFuture<Void> {
        val call: Call?

        try {
            call = this.call
        } catch (e: Exception) {
            // We can't access the call currently, return a no-op and exit
            return CompletableFuture.runAsync { }
        }

        callingSDKEventHandler.onEndCall()
        val option = HangUpOptions()
        /* <END_CALL_FOR_ALL>
        if (isOnCallEndTerminateForAll) {
            option.isForEveryone = true
        }
        </END_CALL_FOR_ALL> */
        endCallCompletableFuture = call.hangUp(option).toJavaUtil()
        return endCallCompletableFuture!!
    }

    override fun admitAll(): CompletableFuture<CallCompositeLobbyErrorCode?> {
        val future = CompletableFuture<CallCompositeLobbyErrorCode?>()
        if (lobbyNullCheck(future)) return future
        nullableCall?.callLobby?.admitAll()?.whenComplete { _, error ->
            if (error != null) {
                var errorCode = CallCompositeLobbyErrorCode.UNKNOWN_ERROR
                if (error.cause is CallingCommunicationException) {
                    errorCode = getLobbyErrorCode(error.cause as CallingCommunicationException)
                }
                future.complete(errorCode)
            } else {
                future.complete(null)
            }
        }
        return future
    }

    override fun admit(userIdentifier: String): CompletableFuture<CallCompositeLobbyErrorCode?> {
        val future = CompletableFuture<CallCompositeLobbyErrorCode?>()
        if (lobbyNullCheck(future)) return future
        val participant = nullableCall?.remoteParticipants?.find { it.identifier.rawId.equals(userIdentifier) }
        participant?.let {
            nullableCall?.callLobby?.admit(listOf(it.identifier))?.whenComplete { _, error ->
                if (error != null) {
                    var errorCode = CallCompositeLobbyErrorCode.UNKNOWN_ERROR
                    if (error.cause is CallingCommunicationException) {
                        errorCode = getLobbyErrorCode(error.cause as CallingCommunicationException)
                    }
                    future.complete(errorCode)
                } else {
                    future.complete(null)
                }
            }
        }
        return future
    }

    private fun lobbyNullCheck(future: CompletableFuture<CallCompositeLobbyErrorCode?>): Boolean {
        if (nullableCall == null || nullableCall?.callLobby == null) {
            future.complete(CallCompositeLobbyErrorCode.UNKNOWN_ERROR)
            return true
        }
        return false
    }

    override fun reject(userIdentifier: String): CompletableFuture<CallCompositeLobbyErrorCode?> {
        val future = CompletableFuture<CallCompositeLobbyErrorCode?>()
        if (lobbyNullCheck(future)) return future
        val participant = nullableCall?.remoteParticipants?.find { it.identifier.rawId.equals(userIdentifier) }
        participant?.let {
            nullableCall?.callLobby?.reject(it.identifier)
                ?.whenComplete { _, error ->
                    if (error != null) {
                        var errorCode = CallCompositeLobbyErrorCode.UNKNOWN_ERROR
                        if (error.cause is CallingCommunicationException) {
                            errorCode = getLobbyErrorCode(error.cause as CallingCommunicationException)
                        }
                        future.complete(errorCode)
                    } else {
                        future.complete(null)
                    }
                }
        }
        return future
    }

    override fun removeParticipant(userIdentifier: String): CompletableFuture<Void> {
        val future = CompletableFuture<Void>()
        val participantToRemove = call.remoteParticipants
            .find {
                it.identifier.rawId == userIdentifier
            }

        participantToRemove?.let {
            call.removeParticipant(it).whenComplete { _, error ->
                if (error != null) {
                    future.completeExceptionally(error)
                } else {
                    future.complete(null)
                }
            }
        }

        return future
    }

    @Synchronized
    override fun dispose() {
        if (!isDisposed.compareAndSet(false, true)) {
            return
        }
        callingSDKEventHandler.dispose()
        // The shared initializer also serves incoming calls; retain its agent until it is explicitly disposed.
        setupCallCompletableFuture.completeExceptionally(IllegalStateException("Calling SDK wrapper is disposed"))
        if (setupStarted) {
            setupFinished.whenComplete { _, _ ->
                synchronized(this) {
                    cleanupResources()
                }
            }
        } else {
            cleanupResources()
        }
    }

    override fun setupCall(): CompletableFuture<Void> {
        synchronized(this) {
            if (isDisposed.get()) {
                return CompletableFuture<Void>().also {
                    it.completeExceptionally(IllegalStateException("Calling SDK wrapper is disposed"))
                }
            }
            if (setupStarted) {
                return setupCallCompletableFuture
            }
            setupStarted = true
        }
        val setupCallClientFuture = callingSDKInitializer.setupCallClient()!!

        setupCallClientFuture
            .thenCompose {
                val deviceManager = synchronized(this) {
                    check(!isDisposed.get()) { "Calling SDK wrapper is disposed" }
                    this.callClient = it
                    createDeviceManager()
                }
                CompletableFuture.allOf(deviceManager, createCallAgent())
            }
            .whenComplete { _, error ->
                if (error != null) {
                    setupCallCompletableFuture.completeExceptionally(error)
                } else {
                    setupCallCompletableFuture.complete(null)
                }
                setupFinished.complete(null)
            }

        return setupCallCompletableFuture
    }

    override fun getCapabilities(): Set<ParticipantCapabilityType> {
        val capabilitiesFeature = nullableCall?.feature { CapabilitiesCallFeature::class.java }
        capabilitiesFeature?.capabilities?.let { capabilities ->
            val filtered = capabilities
                .mapNotNull { it.into() }
                .filter { it.isAllowed }
                .map { it.type }

            return filtered.toSet()
        }

        return emptySet()
    }

    override fun startCall(
        cameraState: CameraState,
        audioState: AudioState,
    ): CompletableFuture<Void> {
        val startCallCompletableFuture = CompletableFuture<Void>()
        createCallAgent().thenAccept { agent: CallAgent ->
            synchronized(this) {
                check(!isDisposed.get()) { "Calling SDK wrapper is disposed" }
                val audioOptions = OutgoingAudioOptions()
                audioOptions.isMuted = (audioState.operation != AudioOperationalStatus.ON)
                // Camera startup may still be waiting for a local video stream.
                if (camerasCountStateFlow.value != 0 && cameraState.operation != CameraOperationalStatus.OFF) {
                    getLocalVideoStream().whenComplete { videoStream, error ->
                        synchronized(this) {
                            check(!isDisposed.get()) { "Calling SDK wrapper is disposed" }
                            val videoOptions = OutgoingVideoOptions()
                            if (error == null) {
                                val localVideoStreams =
                                    arrayOf(videoStream.native as NativeLocalVideoStream)
                                videoOptions.setOutgoingVideoStreams(localVideoStreams.asList())
                            }
                            connectCall(agent, audioOptions, videoOptions)
                            startCallCompletableFuture.complete(null)
                        }
                    }.exceptionally { error ->
                        onJoinCallFailed(startCallCompletableFuture, error)
                    }
                } else {
                    connectCall(agent, audioOptions, null)
                    startCallCompletableFuture.complete(null)
                }
            }
        }
            .exceptionally { error ->
                onJoinCallFailed(startCallCompletableFuture, error)
            }

        return startCallCompletableFuture
    }

    override fun turnOnVideoAsync(): CompletableFuture<LocalVideoStream> {
        val result = CompletableFuture<LocalVideoStream>()
        this.getLocalVideoStream()
            .thenCompose { videoStream: LocalVideoStream ->
                call.startVideo(context, videoStream.native as NativeLocalVideoStream)
                    .toJavaUtil()
                    .whenComplete { _, error: Throwable? ->
                        if (error != null) {
                            result.completeExceptionally(error)
                        } else {
                            result.complete(videoStream)
                        }
                    }
            }
            .exceptionally { error ->
                result.completeExceptionally(error)
                null
            }

        return result
    }

    override fun turnOffVideoAsync(): CompletableFuture<Void> {
        val result = CompletableFuture<Void>()
        this.getLocalVideoStream()
            .thenAccept { videoStream: LocalVideoStream ->
                call.stopVideo(context, videoStream.native as NativeLocalVideoStream)
                    .whenComplete { _, error: Throwable? ->
                        if (error != null) {
                            result.completeExceptionally(error)
                        } else {
                            result.complete(null)
                        }
                    }
            }
            .exceptionally { error ->
                onJoinCallFailed(result, error)
            }
        return result
    }

    override fun switchCameraAsync(): CompletableFuture<CameraDeviceSelectionStatus> {
        return if (isAndroidTV(context)) {
            switchCameraAsyncAndroidTV()
        } else {
            switchCameraAsyncMobile()
        }
    }

    override fun turnOnMicAsync(): CompletableFuture<Void> {
        return call.unmute(context).toJavaUtil()
    }

    override fun turnOffMicAsync(): CompletableFuture<Void> {
        return call.mute(context).toJavaUtil()
    }

    override fun getLocalVideoStream(): CompletableFuture<LocalVideoStream> {
        return setupCallCompletableFuture.thenCompose {
            synchronized(this) {
                check(!isDisposed.get()) { "Calling SDK wrapper is disposed" }
                val stream = getLocalVideoStreamCompletableFuture()
                if (!stream.isDone) {
                    initializeCameras()
                        .thenApply {
                            synchronized(this) {
                                check(!isDisposed.get()) { "Calling SDK wrapper is disposed" }
                                val desiredCamera = if (isAndroidTV(context)) {
                                    getCameraByFacingTypeSelection()
                                } else {
                                    getCamera(CameraFacing.FRONT)
                                }
                                LocalVideoStreamWrapper(
                                    NativeLocalVideoStream(
                                        desiredCamera,
                                        context
                                    )
                                )
                            }
                        }
                        .whenComplete { video, error ->
                            if (error != null) {
                                stream.completeExceptionally(error)
                            } else {
                                stream.complete(video)
                            }
                        }
                }
                stream
            }
        }
    }

    override fun setTelecomManagerAudioRoute(audioRoute: Int) {
        if (nullableCall != null) {
            call.setTelecomManagerAudioRoute(audioRoute)
        }
    }

    //region Captions
    override fun getCaptionsSupportedSpokenLanguagesSharedFlow() =
        callingSDKEventHandler.getCaptionsSupportedSpokenLanguagesSharedFlow()

    override fun getCaptionsSupportedCaptionLanguagesSharedFlow() =
        callingSDKEventHandler.getCaptionsSupportedCaptionLanguagesSharedFlow()

    override fun getIsCaptionsTranslationSupportedSharedFlow() =
        callingSDKEventHandler.getIsCaptionsTranslationSupportedSharedFlow()

    override fun getCaptionsReceivedSharedFlow() =
        callingSDKEventHandler.getCaptionsReceivedSharedFlow()

    override fun getActiveSpokenLanguageChangedSharedFlow() =
        callingSDKEventHandler.getActiveSpokenLanguageChangedSharedFlow()

    override fun getActiveCaptionLanguageChangedSharedFlow() =
        callingSDKEventHandler.getActiveCaptionLanguageChangedSharedFlow()

    override fun getCaptionsEnabledChangedSharedFlow() =
        callingSDKEventHandler.getCaptionsEnabledChangedSharedFlow()

    override fun getCaptionsTypeChangedSharedFlow() =
        callingSDKEventHandler.getCaptionsTypeChangedSharedFlow()

    /*  <CALL_START_TIME>
    override fun getCallStartTime(): Date? {
        if (nullableCall != null) {
            return call.startTime
        }
        return null
    }
    </CALL_START_TIME> */

    override fun startCaptions(spokenLanguage: String?): CompletableFuture<Void> {
        val resultFuture = CompletableFuture<Void>()
        val captionsFeature = call.feature(Features.CAPTIONS)
        captionsFeature.captions.whenComplete { callCaptions, throwable ->
            if (throwable != null) {
                resultFuture.completeExceptionally(throwable)
            } else {
                val captionsOptions = StartCaptionsOptions()
                if (!spokenLanguage.isNullOrEmpty()) {
                    captionsOptions.spokenLanguage = spokenLanguage
                } else if (this.compositeCaptionsOptions?.spokenLanguage?.isNotEmpty() == true) {
                    captionsOptions.spokenLanguage = this.compositeCaptionsOptions.spokenLanguage
                }
                callCaptions.startCaptions(captionsOptions)
                    .whenComplete { _, error: Throwable? ->
                        if (error != null) {
                            resultFuture.completeExceptionally(error)
                        } else {
                            callingSDKEventHandler.onCaptionsStart(callCaptions)
                            resultFuture.complete(null)
                        }
                    }
            }
        }
        return resultFuture
    }

    override fun stopCaptions(): CompletableFuture<Void> {
        val resultFuture = CompletableFuture<Void>()
        val captionsFeature = call.feature(Features.CAPTIONS)
        captionsFeature.captions.whenComplete { callCaptions, throwable ->
            if (throwable != null) {
                resultFuture.completeExceptionally(throwable)
            } else {
                callCaptions.stopCaptions()
                    .whenComplete { _, error: Throwable? ->
                        if (error != null) {
                            resultFuture.completeExceptionally(error)
                        } else {
                            callingSDKEventHandler.onCaptionsStop(callCaptions)
                            resultFuture.complete(null)
                        }
                    }
            }
        }
        return resultFuture
    }

    override fun setCaptionsSpokenLanguage(language: String): CompletableFuture<Void> {
        val resultFuture = CompletableFuture<Void>()
        val captionsFeature = call.feature(Features.CAPTIONS)
        captionsFeature.captions.whenComplete { callCaptions, throwable ->
            if (throwable != null) {
                resultFuture.completeExceptionally(throwable)
            } else {
                callCaptions.setSpokenLanguage(language)
                    .whenComplete { _, error: Throwable? ->
                        if (error != null) {
                            resultFuture.completeExceptionally(error)
                        } else {
                            resultFuture.complete(null)
                        }
                    }
            }
        }
        return resultFuture
    }

    override fun setCaptionsCaptionLanguage(language: String): CompletableFuture<Void> {
        val resultFuture = CompletableFuture<Void>()
        val captionsFeature = call.feature(Features.CAPTIONS)
        captionsFeature.captions.whenComplete { callCaptions, throwable ->
            if (throwable != null) {
                resultFuture.completeExceptionally(throwable)
            } else {
                if (callCaptions !is TeamsCaptions) {
                    resultFuture.complete(null)
                }
                (callCaptions as TeamsCaptions).setCaptionLanguage(language)
                    .whenComplete { _, error: Throwable? ->
                        if (error != null) {
                            resultFuture.completeExceptionally(error)
                        } else {
                            resultFuture.complete(null)
                        }
                    }
            }
        }
        return resultFuture
    }
    //endregion

    private fun createCallAgent(): CompletableFuture<CallAgent> {
        if (isDisposed.get()) {
            return CompletableFuture<CallAgent>().also {
                it.completeExceptionally(IllegalStateException("Calling SDK wrapper is disposed"))
            }
        }
        return callingSDKInitializer.createCallAgent().thenApply { agent ->
            check(!isDisposed.get()) { "Calling SDK wrapper is disposed" }
            agent
        }
    }

    @Synchronized
    private fun connectCall(
        agent: CallAgent,
        audioOptions: OutgoingAudioOptions,
        videoOptions: OutgoingVideoOptions?
    ) {
        check(!isDisposed.get()) { "Calling SDK wrapper is disposed" }
        if (callConfig.callType == CallType.ONE_TO_N_OUTGOING) {
            val startCallOptions = StartCallOptions()
            startCallOptions.outgoingAudioOptions = audioOptions
            videoOptions?.let { startCallOptions.outgoingVideoOptions = videoOptions }
            if (callConfig.participants == null || callConfig.participants?.isEmpty() == true) {
                throw CallCompositeException(
                    "Participants are not set",
                    IllegalStateException()
                )
            }
            nullableCall = agent.startCall(context, callConfig.participants, startCallOptions)
            callingSDKEventHandler.onCallCreated(call, callConfig.callType)
        } else if (callConfig.callType == CallType.ONE_TO_ONE_INCOMING) {
            val incomingCall = callingSDKInitializer.getIncomingCall()
            if (incomingCall == null || callConfig.incomingCallId != incomingCall.id) {
                throw CallCompositeException(
                    "Incoming call not found",
                    IllegalStateException()
                )
            }
            val acceptCallOptions = AcceptCallOptions()
            videoOptions.let { acceptCallOptions.outgoingVideoOptions = videoOptions }
            acceptCallOptions.outgoingAudioOptions = audioOptions
            nullableCall = incomingCall.accept(context, acceptCallOptions)?.get()
            callingSDKEventHandler.onCallCreated(call, callConfig.callType)
        } else {
            val joinCallOptions = JoinCallOptions()
            joinCallOptions.outgoingAudioOptions = audioOptions
            videoOptions?.let { joinCallOptions.outgoingVideoOptions = videoOptions }
            val callLocator: JoinMeetingLocator = when (callConfig.callType) {
                CallType.GROUP_CALL -> GroupCallLocator(callConfig.groupId)
                CallType.TEAMS_MEETING -> {
                    if (!callConfig.meetingLink.isNullOrEmpty()) {
                        TeamsMeetingLinkLocator(callConfig.meetingLink)
                    } else if (!callConfig.meetingId.isNullOrEmpty() && !callConfig.meetingPasscode.isNullOrEmpty()) {
                        TeamsMeetingIdLocator(callConfig.meetingId, callConfig.meetingPasscode)
                    } else {
                        throw CallCompositeException(
                            "Teams Meeting information is incomplete",
                            IllegalStateException()
                        )
                    }
                }
                CallType.ROOMS_CALL -> RoomCallLocator(callConfig.roomId)
                else -> {
                    throw CallCompositeException(
                        "Unsupported call type",
                        IllegalStateException()
                    )
                }
            }
            nullableCall = agent.join(context, callLocator, joinCallOptions)
            callingSDKEventHandler.onCallCreated(call, callConfig.callType)
        }
    }

    private fun getDeviceManagerCompletableFuture(): CompletableFuture<DeviceManager> {
        if (deviceManagerCompletableFuture == null ||
            deviceManagerCompletableFuture?.isCompletedExceptionally == true
        ) {
            deviceManagerCompletableFuture = CompletableFuture<DeviceManager>()
        }
        return deviceManagerCompletableFuture!!
    }

    private fun createDeviceManager(): CompletableFuture<DeviceManager> {
        val deviceManagerCompletableFuture = getDeviceManagerCompletableFuture()
        val client = callClient
        if (isDisposed.get() || client == null) {
            deviceManagerCompletableFuture.completeExceptionally(
                IllegalStateException("Calling SDK client is unavailable")
            )
            return deviceManagerCompletableFuture
        }
        if (deviceManagerCompletableFuture.isCompletedExceptionally ||
            !deviceManagerCompletableFuture.isDone
        ) {
            client.getDeviceManager(context)
                .whenComplete { deviceManager: DeviceManager, getDeviceManagerError ->
                    if (isDisposed.get() || getDeviceManagerError != null) {
                        deviceManagerCompletableFuture.completeExceptionally(
                            getDeviceManagerError ?: IllegalStateException("Calling SDK wrapper is disposed")
                        )
                    } else {
                        deviceManagerCompletableFuture.complete(deviceManager)
                    }
                }
        }

        return deviceManagerCompletableFuture
    }

    @Synchronized
    private fun initializeCameras(): CompletableFuture<Void> {
        check(!isDisposed.get()) { "Calling SDK wrapper is disposed" }
        val existing = camerasInitializedCompletableFuture
        if (existing != null) {
            return existing
        }
        val result = CompletableFuture<Void>()
        camerasInitializedCompletableFuture = result
        getDeviceManagerCompletableFuture().whenComplete { deviceManager, error ->
            synchronized(this) {
                if (isDisposed.get() || error != null) {
                    result.completeExceptionally(error ?: IllegalStateException("Calling SDK wrapper is disposed"))
                } else {
                    videoDevicesUpdatedListener =
                        VideoDevicesUpdatedListener {
                            synchronized(this) {
                                if (!isDisposed.get()) {
                                    completeCamerasInitializedCompletableFuture()
                                }
                            }
                        }
                    deviceManager?.addOnCamerasUpdatedListener(videoDevicesUpdatedListener)
                    completeCamerasInitializedCompletableFuture()
                }
            }
        }

        return result
    }

    private fun cameraExist() = getDeviceManagerCompletableFuture().get().cameras.isNotEmpty()

    private fun completeCamerasInitializedCompletableFuture() {
        camerasCountStateFlow.value =
            getDeviceManagerCompletableFuture().get().cameras.size
        if ((isAndroidTV(context) && cameraExist()) || doFrontAndBackCamerasExist()) {
            camerasInitializedCompletableFuture?.complete(null)
        }
    }

    // predefined order to return camera
    private fun getCameraByFacingTypeSelection(): com.azure.android.communication.calling.VideoDeviceInfo? {
        listOf(
            CameraFacing.FRONT,
            CameraFacing.BACK,
            CameraFacing.EXTERNAL,
            CameraFacing.PANORAMIC,
            CameraFacing.LEFT_FRONT,
            CameraFacing.RIGHT_FRONT,
            CameraFacing.UNKNOWN
        ).forEach {
            val camera = getCamera(it)
            if (camera != null) {
                return camera
            }
        }
        return null
    }

    private fun doFrontAndBackCamerasExist(): Boolean {
        return getCamera(CameraFacing.FRONT) != null &&
            getCamera(CameraFacing.BACK) != null
    }

    private fun getCamera(
        cameraFacing: CameraFacing,
    ) = getDeviceManagerCompletableFuture().get().cameras?.find {
        it.cameraFacing.name.equals(
            cameraFacing.name,
            ignoreCase = true
        )
    }

    private fun getNextCamera(deviceId: String): com.azure.android.communication.calling.VideoDeviceInfo? {
        val cameras = getDeviceManagerCompletableFuture().get().cameras
        val deviceIndex = cameras?.indexOfFirst { it.id == deviceId }
        deviceIndex?.let {
            val nextCameraIndex = (deviceIndex + 1) % cameras.size
            return cameras[nextCameraIndex]
        }
        return null
    }

    private fun getLocalVideoStreamCompletableFuture(): CompletableFuture<LocalVideoStream> {
        if (localVideoStreamCompletableFuture == null || localVideoStreamCompletableFuture?.isCompletedExceptionally == true ||
            localVideoStreamCompletableFuture?.isCancelled == true
        ) {
            localVideoStreamCompletableFuture = CompletableFuture<LocalVideoStream>()
        }
        return localVideoStreamCompletableFuture!!
    }

    private fun cleanupResources() {
        videoDevicesUpdatedListener?.let {
            val deviceManager = deviceManagerCompletableFuture
            if (deviceManager?.isCompletedExceptionally == false) {
                deviceManager.getNow(null)?.removeOnCamerasUpdatedListener(it)
            }
        }
        val error = IllegalStateException("Calling SDK wrapper is disposed")
        localVideoStreamCompletableFuture?.completeExceptionally(error)
        camerasInitializedCompletableFuture?.completeExceptionally(error)
        videoDevicesUpdatedListener = null
        callClient = null
        nullableCall = null
        localVideoStreamCompletableFuture = null
        camerasInitializedCompletableFuture = null
        deviceManagerCompletableFuture = null
        endCallCompletableFuture?.complete(null)
    }

    private fun switchCameraAsyncAndroidTV(): CompletableFuture<CameraDeviceSelectionStatus> {
        val result = CompletableFuture<CameraDeviceSelectionStatus>()
        this.getLocalVideoStream()
            .thenAccept { videoStream: LocalVideoStream ->
                initializeCameras().thenAccept {
                    val desiredCamera = getNextCamera(videoStream.source.id)
                    if (desiredCamera == null) {
                        result.completeExceptionally(null)
                    } else {
                        videoStream.switchSource(desiredCamera.into())
                            .exceptionally {
                                result.completeExceptionally(it)
                                null
                            }.thenRun {
                                val cameraDeviceSelectionStatus =
                                    when (desiredCamera.cameraFacing) {
                                        CameraFacing.FRONT -> CameraDeviceSelectionStatus.FRONT
                                        CameraFacing.BACK -> CameraDeviceSelectionStatus.BACK
                                        CameraFacing.UNKNOWN -> CameraDeviceSelectionStatus.UNKNOWN
                                        CameraFacing.RIGHT_FRONT -> CameraDeviceSelectionStatus.RIGHT_FRONT
                                        CameraFacing.LEFT_FRONT -> CameraDeviceSelectionStatus.LEFT_FRONT
                                        CameraFacing.PANORAMIC -> CameraDeviceSelectionStatus.PANORAMIC
                                        CameraFacing.EXTERNAL -> CameraDeviceSelectionStatus.EXTERNAL
                                        else -> null
                                    }

                                when (cameraDeviceSelectionStatus) {
                                    null -> result.completeExceptionally(
                                        Throwable(
                                            "Not supported camera facing type"
                                        )
                                    )
                                    else -> result.complete(cameraDeviceSelectionStatus)
                                }
                            }
                    }
                }
            }
            .exceptionally { error ->
                result.completeExceptionally(error)
                null
            }

        return result
    }

    private fun switchCameraAsyncMobile(): CompletableFuture<CameraDeviceSelectionStatus> {
        val result = CompletableFuture<CameraDeviceSelectionStatus>()
        this.getLocalVideoStream()
            .thenAccept { videoStream: LocalVideoStream ->
                val desiredCameraState = when (videoStream.source.cameraFacing) {
                    CameraFacing.FRONT -> CameraFacing.BACK
                    else -> CameraFacing.FRONT
                }

                initializeCameras().thenAccept {

                    val desiredCamera =
                        getCamera(
                            desiredCameraState,
                        )

                    if (desiredCamera == null) {
                        result.completeExceptionally(null)
                    } else {
                        videoStream.switchSource(desiredCamera.into())
                            .exceptionally {
                                result.completeExceptionally(it)
                                null
                            }.thenRun {
                                val cameraDeviceSelectionStatus =
                                    when (desiredCamera.cameraFacing) {
                                        CameraFacing.FRONT -> CameraDeviceSelectionStatus.FRONT
                                        CameraFacing.BACK -> CameraDeviceSelectionStatus.BACK
                                        else -> null
                                    }

                                when (cameraDeviceSelectionStatus) {
                                    null -> result.completeExceptionally(
                                        Throwable(
                                            "Not supported camera facing type"
                                        )
                                    )
                                    else -> result.complete(cameraDeviceSelectionStatus)
                                }
                            }
                    }
                }
            }
            .exceptionally { error ->
                result.completeExceptionally(error)
                null
            }

        return result
    }

    private fun onJoinCallFailed(
        startCallCompletableFuture: CompletableFuture<Void>,
        error: Throwable?,
    ): Nothing? {
        startCallCompletableFuture.completeExceptionally(error)
        return null
    }
}
