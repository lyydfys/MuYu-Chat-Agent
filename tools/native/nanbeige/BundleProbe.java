import java.util.*;

/** Isolated SDK smoke test. Reflection permits javac 17 with Java 25 SDK bytecode in D8. */
public final class BundleProbe {
    static Class<?> type(String name) throws Exception {
        return Class.forName("com.google.ai.edge.litertlm."+name);
    }
    public static void main(String[] args) throws Exception {
        String dir=args[0];
        for (String name:new String[]{"QnnSystem","QnnHtp","QnnHtp"+args[1]+"Stub","LiteRtDispatch_Qualcomm"})
            System.load(dir+"/lib"+name+".so");
        long t=System.nanoTime();
        Class<?> flags=type("ExperimentalFlags");
        flags.getMethod("setEnableBenchmark",boolean.class).invoke(flags.getField("INSTANCE").get(null),true);
        Object npu=type("Backend$NPU").getConstructor(String.class).newInstance(dir);
        Class<?> backend=type("Backend"), config=type("EngineConfig");
        Object settings=config.getConstructor(String.class,backend,backend,backend,
                Integer.class,Integer.class,String.class).newInstance(
                dir+"/Nanbeige4.3-3B-SM8750.litertlm",npu,null,null,120,null,dir);
        try (AutoCloseable engine=(AutoCloseable)type("Engine").getConstructor(config).newInstance(settings)) {
            type("Engine").getMethod("initialize").invoke(engine);
            System.err.println("NBG LM READY "+(System.nanoTime()-t)/1e6);
            Class<?> cc=type("ConversationConfig");
            try (AutoCloseable conversation=(AutoCloseable)type("Engine").getMethod("createConversation",cc)
                    .invoke(engine,cc.getConstructor().newInstance())) {
                long start=System.nanoTime();
                Object response=type("Conversation").getMethod("sendMessage",String.class,Map.class,
                        type("RepetitionPenaltyConfig"),type("NoRepeatNgramConfig"),
                        type("SuppressTokensConfig"),Integer.class,type("ThinkingConfig"))
                        .invoke(conversation,args[2],Collections.emptyMap(),null,null,null,16,
                                type("ThinkingConfig").getConstructor(boolean.class,int.class).newInstance(false,0));
                System.err.println("NBG LM REPLY "+response+" elapsedMs="+(System.nanoTime()-start)/1e6);
                Object info=type("Conversation").getMethod("getBenchmarkInfo").invoke(conversation);
                System.err.println("NBG METRICS "+info);
                if (response.toString().trim().isEmpty()) throw new AssertionError("empty answer");
            }
        }
    }
}

