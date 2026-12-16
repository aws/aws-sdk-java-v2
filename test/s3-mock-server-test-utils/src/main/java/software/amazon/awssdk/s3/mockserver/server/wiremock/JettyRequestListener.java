/*
 * Copyright Amazon.com, Inc. or its affiliates. All Rights Reserved.
 *
 * Licensed under the Apache License, Version 2.0 (the "License").
 * You may not use this file except in compliance with the License.
 * A copy of the License is located at
 *
 *  http://aws.amazon.com/apache2.0
 *
 * or in the "license" file accompanying this file. This file is distributed
 * on an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either
 * express or implied. See the License for the specific language governing
 * permissions and limitations under the License.
 */

package software.amazon.awssdk.s3.mockserver.server.wiremock;

import com.github.tomakehurst.wiremock.WireMockServer;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

public final class JettyRequestListener {

    static final String ATTRIBUTE = "software.amazon.awssdk.s3.mockserver.server.wiremock.exchange";

    private JettyRequestListener() {
    }

    public interface Events {
        Object begin(String method, String target, List<String[]> headers);

        void content(Object handle, ByteBuffer bytes);

        void requestEnded(Object handle);

        void requestFailed(Object handle, Throwable failure);

        void responseFailed(Object handle, Throwable failure);

        void completed(Object handle);
    }

    public static void install(WireMockServer server, Events events) {
        Object jetty;
        Class<?> listenerType;
        Object[] connectors;
        try {
            jetty = field(field(server, "httpServer"), "jettyServer");
            String jettyPackage = jetty.getClass().getPackage().getName();
            listenerType = Class.forName(jettyPackage + ".HttpChannel$Listener", false, jetty.getClass().getClassLoader());
            connectors = (Object[]) jetty.getClass().getMethod("getConnectors").invoke(jetty);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("cannot reach this WireMock's Jetty to attach the request listener: " + e, e);
        }
        for (String name : new String[] {"onRequestBegin", "onRequestContent", "onRequestEnd", "onRequestFailure",
                "onDispatchFailure", "onResponseFailure", "onComplete"}) {
            if (!declares(listenerType, name)) {
                throw new IllegalStateException(listenerType.getName() + " has no method " + name
                        + "; this WireMock's Jetty cannot report requests to the listener");
            }
        }
        if (connectors.length == 0) {
            throw new IllegalStateException("this WireMock's Jetty has no connector to attach the request listener to");
        }
        Object listener = Proxy.newProxyInstance(listenerType.getClassLoader(), new Class<?>[] {listenerType},
                handler(events));
        try {
            for (Object connector : connectors) {
                connector.getClass().getMethod("addBean", Object.class).invoke(connector, listener);
            }
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("cannot add the request listener to a Jetty connector: " + e, e);
        }
    }

    public static Object handleOf(com.github.tomakehurst.wiremock.http.Request request) {
        try {
            Object servlet = servletRequestOf(request);
            if (servlet == null) {
                return null;
            }
            return servlet.getClass().getMethod("getAttribute", String.class).invoke(servlet, ATTRIBUTE);
        } catch (ReflectiveOperationException e) {
            return null;
        }
    }

    private static Object servletRequestOf(Object request) throws IllegalAccessException {
        for (Class<?> c = request.getClass(); c != null; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (f.getName().equals("request")) {
                    f.setAccessible(true);
                    return f.get(request);
                }
            }
        }
        return null;
    }

    private static boolean declares(Class<?> type, String name) {
        for (Method m : type.getMethods()) {
            if (m.getName().equals(name)) {
                return true;
            }
        }
        return false;
    }

    private static InvocationHandler handler(Events events) {
        return (proxy, method, args) -> {
            if (method.getDeclaringClass() == Object.class) {
                return objectMethod(proxy, method, args);
            }
            if (args == null || args.length == 0) {
                return null;
            }
            Object request = args[0];
            switch (method.getName()) {
                case "onRequestBegin":
                    begin(events, request);
                    break;
                case "onRequestContent":
                    Object contentHandle = handle(request);
                    if (contentHandle != null) {
                        events.content(contentHandle, ((ByteBuffer) args[1]).duplicate());
                    }
                    break;
                case "onRequestEnd":
                    Object endHandle = handle(request);
                    if (endHandle != null) {
                        events.requestEnded(endHandle);
                    }
                    break;
                case "onRequestFailure":
                case "onDispatchFailure":
                    Object failedHandle = handle(request);
                    if (failedHandle != null) {
                        events.requestFailed(failedHandle, (Throwable) args[1]);
                    }
                    break;
                case "onResponseFailure":
                    Object responseHandle = handle(request);
                    if (responseHandle != null) {
                        events.responseFailed(responseHandle, (Throwable) args[1]);
                    }
                    break;
                case "onComplete":
                    Object completeHandle = handle(request);
                    if (completeHandle != null) {
                        events.completed(completeHandle);
                    }
                    break;
                default:
                    break;
            }
            return null;
        };
    }

    private static Object objectMethod(Object proxy, Method method, Object[] args) {
        switch (method.getName()) {
            case "equals":
                return proxy == args[0];
            case "hashCode":
                return System.identityHashCode(proxy);
            default:
                return JettyRequestListener.class.getSimpleName();
        }
    }

    private static void begin(Events events, Object request) throws ReflectiveOperationException {
        String method = (String) call(request, "getMethod");
        String path = (String) call(request, "getRequestURI");
        if ("CONNECT".equals(method)) {
            return;
        }
        String query = (String) call(request, "getQueryString");
        List<String[]> headers = new ArrayList<>();
        for (Object field : (Iterable<?>) call(request, "getHttpFields")) {
            headers.add(new String[] {(String) call(field, "getName"), (String) call(field, "getValue")});
        }
        Object handle = events.begin(method, (path == null ? "" : path) + (query == null ? "" : "?" + query), headers);
        if (handle != null) {
            request.getClass().getMethod("setAttribute", String.class, Object.class).invoke(request, ATTRIBUTE, handle);
        }
    }

    private static Object handle(Object request) throws ReflectiveOperationException {
        return request.getClass().getMethod("getAttribute", String.class).invoke(request, ATTRIBUTE);
    }

    private static Object call(Object target, String name) throws ReflectiveOperationException {
        return target.getClass().getMethod(name).invoke(target);
    }

    static Object field(Object target, String name) throws ReflectiveOperationException {
        for (Class<?> c = target.getClass(); c != null; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f.get(target);
            } catch (NoSuchFieldException e) {
                continue;
            }
        }
        throw new NoSuchFieldException(target.getClass().getName() + "." + name);
    }
}
