package me.arshman.igenhancer.mods.network;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class IGNetworkInterceptorTest {

    @Test
    public void analyticsFilter_preservesGraphqlAndAuthOnMetaHosts() {
        assertFalse(IGNetworkInterceptor.shouldDropAnalyticsRequest("graph.instagram.com", "/graphql"));
        assertFalse(IGNetworkInterceptor.shouldDropAnalyticsRequest("graph.facebook.com", "/graphql"));
        assertFalse(IGNetworkInterceptor.shouldDropAnalyticsRequest("graph.facebook.com", "/v19.0/me"));
        assertFalse(IGNetworkInterceptor.shouldDropAnalyticsRequest("graph.instagram.com", "/oauth/access_token"));
        assertFalse(IGNetworkInterceptor.shouldDropAnalyticsRequest("i.instagram.com", "/api/v1/accounts/login/"));
        assertFalse(IGNetworkInterceptor.shouldDropAnalyticsRequest("i.instagram.com", "/api/v1/accounts/current_user/"));
    }

    @Test
    public void analyticsFilter_dropsTelemetryAndLoggingEndpoints() {
        assertTrue(IGNetworkInterceptor.shouldDropAnalyticsRequest("i.instagram.com", "/api/v1/logging_client_events"));
        assertTrue(IGNetworkInterceptor.shouldDropAnalyticsRequest("graph.instagram.com", "/logging_client_events"));
        assertTrue(IGNetworkInterceptor.shouldDropAnalyticsRequest("graph.facebook.com", "/v2/falco_batch"));
        assertTrue(IGNetworkInterceptor.shouldDropAnalyticsRequest("graph.facebook.com", "/ads_measurement/event"));
        assertTrue(IGNetworkInterceptor.shouldDropAnalyticsRequest("graph.instagram.com", "/qpl/trace"));
        assertTrue(IGNetworkInterceptor.shouldDropAnalyticsRequest("graph.facebook.com", "/v1/app_events"));
    }

    @Test
    public void protectedPaths_neverAllowDroppingSessionAuthOrChallengeTraffic() {
        assertTrue(IGNetworkInterceptor.isProtectedAuthOrSessionPath("/api/v1/accounts/login/"));
        assertTrue(IGNetworkInterceptor.isProtectedAuthOrSessionPath("/api/v1/accounts/one_tap_app_login/"));
        assertTrue(IGNetworkInterceptor.isProtectedAuthOrSessionPath("/api/v1/accounts/current_user/"));
        assertTrue(IGNetworkInterceptor.isProtectedAuthOrSessionPath("/api/v1/accounts/two_factor_login/"));
        assertTrue(IGNetworkInterceptor.isProtectedAuthOrSessionPath("/oauth/authorize"));
        assertTrue(IGNetworkInterceptor.isProtectedAuthOrSessionPath("/api/v1/challenge/"));
        assertTrue(IGNetworkInterceptor.isProtectedAuthOrSessionPath("/api/v1/fxcal/ig_sso_users/"));
        assertTrue(IGNetworkInterceptor.isProtectedAuthOrSessionPath("/api/v1/qe/sync/"));
        assertTrue(IGNetworkInterceptor.isProtectedAuthOrSessionPath("/api/v1/launcher/sync/"));

        assertFalse(IGNetworkInterceptor.isProtectedAuthOrSessionPath("/api/v1/feed/timeline/"));
        assertFalse(IGNetworkInterceptor.isProtectedAuthOrSessionPath("/api/v1/clips/discover/"));
        assertFalse(IGNetworkInterceptor.isProtectedAuthOrSessionPath(null));
    }
}
