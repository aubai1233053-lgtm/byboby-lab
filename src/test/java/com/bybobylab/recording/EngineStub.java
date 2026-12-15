package com.bybobylab.recording;

import com.bybobylab.audio.AudioEngine;
import com.bybobylab.audio.AudioTypes.AudioStatus;
import com.bybobylab.audio.NullAudioEngine;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/**
 * A scriptable {@link AudioEngine} for tests: behaves like {@link NullAudioEngine} except for the methods a
 * test overrides, and records every call together with its arguments.
 */
public final class EngineStub implements InvocationHandler {
    /** One call received by the engine. */
    public record Call(String method, Object[] args) {
        public Object arg(int index) { return args[index]; }
    }

    public final NullAudioEngine delegate = new NullAudioEngine("stub engine");
    public final AudioEngine engine = (AudioEngine) Proxy.newProxyInstance(EngineStub.class.getClassLoader(), new Class<?>[] {AudioEngine.class}, this);
    private final List<Call> calls = Collections.synchronizedList(new ArrayList<>());
    private final Map<String, Function<Object[], Object>> answers = new ConcurrentHashMap<>();

    /** Replaces a method (matched by name) with {@code answer}, which receives the call's arguments. */
    public EngineStub on(String method, Function<Object[], Object> answer) {
        answers.put(method, answer);
        return this;
    }

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        Object[] a = args == null ? new Object[0] : args;
        String name = method.getName();
        if (!name.equals("readMeters") && !name.equals("sessionState") && !name.equals("description") && !name.equals("status")) calls.add(new Call(name, a));
        Function<Object[], Object> answer = answers.get(name);
        if (answer != null) return answer.apply(a);
        try {
            return method.invoke(delegate, args);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }

    /** Names of the calls received so far, in order (meter, state and description reads are not recorded). */
    public List<String> names() {
        synchronized (calls) {
            return calls.stream().map(Call::method).toList();
        }
    }

    /** Calls of one method, in order. */
    public List<Call> calls(String method) {
        synchronized (calls) {
            return calls.stream().filter(c -> c.method().equals(method)).toList();
        }
    }

    public Call last(String method) {
        List<Call> list = calls(method);
        if (list.isEmpty()) throw new AssertionError("The engine never received " + method);
        return list.get(list.size() - 1);
    }

    public void clear() { calls.clear(); }

    /** A running device with the given number of input channels. */
    public static AudioStatus running(int inputChannels) {
        return new AudioStatus("running", "wasapi", false, "in", "out", "Test Interface", "Test Interface", 48000, 256, 5.3, inputChannels, 2, List.of(), List.of(),
                4.0, 6.0, true, "", "", 0.05, 0, 100, false, false);
    }
}
