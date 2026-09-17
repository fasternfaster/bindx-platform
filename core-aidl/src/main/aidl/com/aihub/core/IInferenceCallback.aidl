package com.aihub.core;

import android.content.Intent;

oneway interface IInferenceCallback {
    void onRoutingDecided(String route);
    void onToken(String token);
    void onComplete(String finishReason, int promptTokens, int completionTokens);
    void onError(int errorCode, String errorMessage);
    void onConsentRequired(in Intent consentIntent);
}
