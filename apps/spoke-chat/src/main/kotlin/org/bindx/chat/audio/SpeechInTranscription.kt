package org.bindx.chat.audio

/**
 * Integrated speech-in transcription (Sprint 22 Task 15). The orchestration core moved to the shared
 * [org.bindx.core.SpeechInTranscription] (bindx-open spec) so the daemon's STT route for text models that hear
 * (Manager Playground and Benchmark) reuses it; Spoke keeps this name and its behaviour unchanged.
 */
typealias SpeechInTranscription = org.bindx.core.SpeechInTranscription
