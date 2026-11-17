package net.nestworld.compat.ae2.glue;

/** Transformer-side contract: no Minecraft class loading here. */
public final class MolecularTokenContract {
    public static volatile boolean shape;
    public static volatile boolean replayGetter,replayIdentity;
    public static volatile String replayReason="extension not installed";
    public static volatile boolean getterShape;
    public static volatile String getterReason="not checked";
    public static volatile String reason = "not applied";
    private static volatile Boolean known;
    public static boolean knownRaw() {
        if (known != null) return known;
        synchronized (MolecularTokenContract.class) {
            if (known != null) return known;
            try (var input = MolecularTokenContract.class.getClassLoader().getResourceAsStream("com/atir/molecularmanipulator/blockentity/MolecularAutoCrafter.class")) {
                if (input == null) { reason = "molecular class absent"; return known = false; }
                String hash = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(input.readAllBytes()));
                known = hash.equals("221de5d11d5218a287e30e4742289b3cd0065829323d66c78583cb8a12a95b91");
                reason = known ? "known molecular class" : "unknown molecular bytecode"; return known;
            } catch (Exception unavailable) { reason = "raw contract unavailable"; return known = false; }
        }
    }
    private static volatile Boolean auxiliary;
    public static boolean knownAuxiliary() {
        if(auxiliary!=null)return auxiliary;
        synchronized(MolecularTokenContract.class){
            if(auxiliary!=null)return auxiliary;
            try(var input=MolecularTokenContract.class.getClassLoader().getResourceAsStream("dev/shadowsoffire/fastsuite/AuxRecipeManager.class")){
                if(input==null)return auxiliary=false;
                String hash=java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(input.readAllBytes()));
                return auxiliary=hash.equals("c310e6fd58877cc40d38717d2810a171a9b4141eb907e39314a12e1cf73d9b19");
            }catch(Exception unavailable){return auxiliary=false;}
        }
    }
    private MolecularTokenContract() {}
}
