// SPDX-License-Identifier: Apache-2.0
package com.guicedee.rest.client.microprofile;

import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLContextSpi;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLEngineResult;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLHandshakeException;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLServerSocketFactory;
import javax.net.ssl.SSLSession;
import javax.net.ssl.SSLSessionContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManagerFactory;
import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.security.KeyManagementException;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.util.function.BiFunction;

/** TLS material for a client: trust and key stores, and a hostname verifier applied to the finished handshake. */
final class Tls {
    private Tls() {
    }

    /** The material a context is built from. The stores and the verifier are the objects themselves, not copies. */
    private record Material(KeyStore trustStore, KeyStore keyStore, String keyPassword) {}

    private record Verified(SSLContext delegate, HostnameVerifier verifier) {}

    /**
     * Contexts already built. A client built again with the same stores, which is what a dependent injection does, gets
     * the context that was built before, and through it the same HTTP client, instead of a new context and a new
     * client, with its own selector thread, each time.
     */
    private static final BoundedCache<Material, SSLContext> CONTEXTS = new BoundedCache<>(32);
    private static final BoundedCache<Verified, SSLContext> VERIFYING = new BoundedCache<>(32);

    static void clear() {
        CONTEXTS.clear();
        VERIFYING.clear();
    }

    /** Builds a context from the stores, or returns the given context when there is nothing to build. */
    static SSLContext context(SSLContext given, KeyStore trustStore, KeyStore keyStore, char[] keyPassword) {
        if (given != null) return given;
        if (trustStore == null && keyStore == null) return null;
        Material material = new Material(trustStore, keyStore, keyPassword == null ? null : new String(keyPassword));
        return CONTEXTS.get(material, key -> build(trustStore, keyStore, keyPassword));
    }

    private static SSLContext build(KeyStore trustStore, KeyStore keyStore, char[] keyPassword) {
        try {
            TrustManagerFactory trust = null;
            if (trustStore != null) {
                trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
                trust.init(trustStore);
            }
            KeyManagerFactory keys = null;
            if (keyStore != null) {
                keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
                keys.init(keyStore, keyPassword);
            }
            SSLContext context = SSLContext.getInstance("TLS");
            context.init(keys == null ? null : keys.getKeyManagers(), trust == null ? null : trust.getTrustManagers(),
                    new SecureRandom());
            return context;
        } catch (GeneralSecurityException failure) {
            throw new IllegalArgumentException("The TLS material of the client cannot be used", failure);
        }
    }

    /**
     * Wraps the context so a client's hostname verifier decides about the host, as the verifier of a JAX-RS client does.
     * The JDK check against the certificate is switched off for these engines; the verifier replaces it. The same
     * context and verifier give the same wrapper.
     */
    static SSLContext verifying(SSLContext delegate, HostnameVerifier verifier) {
        return VERIFYING.get(new Verified(delegate, verifier), key -> wrap(delegate, verifier));
    }

    private static SSLContext wrap(SSLContext delegate, HostnameVerifier verifier) {
        SSLContext base = delegate;
        if (base == null) {
            try {
                base = SSLContext.getDefault();
            } catch (java.security.NoSuchAlgorithmException failure) {
                throw new IllegalStateException(failure);
            }
        }
        return new VerifyingContext(new Spi(base, verifier), base.getProvider(), base.getProtocol());
    }

    private static final class VerifyingContext extends SSLContext {
        VerifyingContext(SSLContextSpi spi, java.security.Provider provider, String protocol) {
            super(spi, provider, protocol);
        }
    }

    private static final class Spi extends SSLContextSpi {
        private final SSLContext delegate;
        private final HostnameVerifier verifier;

        Spi(SSLContext delegate, HostnameVerifier verifier) {
            this.delegate = delegate;
            this.verifier = verifier;
        }

        @Override protected void engineInit(javax.net.ssl.KeyManager[] km, javax.net.ssl.TrustManager[] tm, SecureRandom random)
                throws KeyManagementException {
            // The delegate is already initialised.
        }
        @Override protected SSLSocketFactory engineGetSocketFactory() { return delegate.getSocketFactory(); }
        @Override protected SSLServerSocketFactory engineGetServerSocketFactory() { return delegate.getServerSocketFactory(); }
        @Override protected SSLEngine engineCreateSSLEngine() { return new Engine(delegate.createSSLEngine(), verifier); }
        @Override protected SSLEngine engineCreateSSLEngine(String host, int port) {
            return new Engine(delegate.createSSLEngine(host, port), verifier);
        }
        @Override protected SSLSessionContext engineGetServerSessionContext() { return delegate.getServerSessionContext(); }
        @Override protected SSLSessionContext engineGetClientSessionContext() { return delegate.getClientSessionContext(); }
        @Override protected SSLParameters engineGetDefaultSSLParameters() { return delegate.getDefaultSSLParameters(); }
        @Override protected SSLParameters engineGetSupportedSSLParameters() { return delegate.getSupportedSSLParameters(); }
    }

    /** An engine that checks the peer host with the verifier once the handshake finishes. */
    private static final class Engine extends SSLEngine {
        private final SSLEngine engine;
        private final HostnameVerifier verifier;
        private boolean verified;

        Engine(SSLEngine engine, HostnameVerifier verifier) {
            this.engine = engine;
            this.verifier = verifier;
        }

        private SSLEngineResult check(SSLEngineResult result) throws SSLException {
            if (!verified && engine.getUseClientMode()
                    && result.getHandshakeStatus() == SSLEngineResult.HandshakeStatus.FINISHED) {
                verified = true;
                String host = engine.getPeerHost();
                if (!verifier.verify(host, engine.getSession())) {
                    throw new SSLHandshakeException("The hostname verifier rejected the host " + host);
                }
            }
            return result;
        }

        @Override public SSLEngineResult wrap(ByteBuffer[] src, int offset, int length, ByteBuffer dst) throws SSLException {
            return check(engine.wrap(src, offset, length, dst));
        }
        @Override public SSLEngineResult unwrap(ByteBuffer src, ByteBuffer[] dst, int offset, int length) throws SSLException {
            return check(engine.unwrap(src, dst, offset, length));
        }
        @Override public String getPeerHost() { return engine.getPeerHost(); }
        @Override public int getPeerPort() { return engine.getPeerPort(); }
        @Override public Runnable getDelegatedTask() { return engine.getDelegatedTask(); }
        @Override public void closeInbound() throws SSLException { engine.closeInbound(); }
        @Override public boolean isInboundDone() { return engine.isInboundDone(); }
        @Override public void closeOutbound() { engine.closeOutbound(); }
        @Override public boolean isOutboundDone() { return engine.isOutboundDone(); }
        @Override public String[] getSupportedCipherSuites() { return engine.getSupportedCipherSuites(); }
        @Override public String[] getEnabledCipherSuites() { return engine.getEnabledCipherSuites(); }
        @Override public void setEnabledCipherSuites(String[] suites) { engine.setEnabledCipherSuites(suites); }
        @Override public String[] getSupportedProtocols() { return engine.getSupportedProtocols(); }
        @Override public String[] getEnabledProtocols() { return engine.getEnabledProtocols(); }
        @Override public void setEnabledProtocols(String[] protocols) { engine.setEnabledProtocols(protocols); }
        @Override public SSLSession getSession() { return engine.getSession(); }
        @Override public SSLSession getHandshakeSession() { return engine.getHandshakeSession(); }
        @Override public void beginHandshake() throws SSLException { engine.beginHandshake(); }
        @Override public SSLEngineResult.HandshakeStatus getHandshakeStatus() { return engine.getHandshakeStatus(); }
        @Override public void setUseClientMode(boolean mode) { engine.setUseClientMode(mode); }
        @Override public boolean getUseClientMode() { return engine.getUseClientMode(); }
        @Override public void setNeedClientAuth(boolean need) { engine.setNeedClientAuth(need); }
        @Override public boolean getNeedClientAuth() { return engine.getNeedClientAuth(); }
        @Override public void setWantClientAuth(boolean want) { engine.setWantClientAuth(want); }
        @Override public boolean getWantClientAuth() { return engine.getWantClientAuth(); }
        @Override public void setEnableSessionCreation(boolean flag) { engine.setEnableSessionCreation(flag); }
        @Override public boolean getEnableSessionCreation() { return engine.getEnableSessionCreation(); }
        @Override public SSLParameters getSSLParameters() { return engine.getSSLParameters(); }
        @Override public void setSSLParameters(SSLParameters parameters) {
            // The verifier owns the host check, so the JDK identification algorithm is dropped.
            parameters.setEndpointIdentificationAlgorithm(null);
            engine.setSSLParameters(parameters);
        }
        @Override public String getApplicationProtocol() { return engine.getApplicationProtocol(); }
        @Override public String getHandshakeApplicationProtocol() { return engine.getHandshakeApplicationProtocol(); }
        @Override public void setHandshakeApplicationProtocolSelector(BiFunction<SSLEngine, java.util.List<String>, String> selector) {
            engine.setHandshakeApplicationProtocolSelector(selector);
        }
        @Override public BiFunction<SSLEngine, java.util.List<String>, String> getHandshakeApplicationProtocolSelector() {
            return engine.getHandshakeApplicationProtocolSelector();
        }
    }
}
