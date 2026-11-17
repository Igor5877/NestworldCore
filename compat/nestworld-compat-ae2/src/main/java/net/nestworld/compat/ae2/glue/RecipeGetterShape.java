package net.nestworld.compat.ae2.glue;

import java.nio.file.*;
import java.lang.management.ManagementFactory;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;

/** Inspects the current VM's final filtered Mixin export. Does not transform or load Minecraft classes. */
final class RecipeGetterShape {
    private static boolean checked;
    static void ensure(){
        if(checked)return;checked=true;
        long started=ManagementFactory.getRuntimeMXBean().getStartTime();
        for(String folder:java.util.List.of("class","classes")){
            Path path=Path.of(".mixin.out",folder,"net/minecraft/world/item/crafting/RecipeManager.class");
            try {
                if(!Files.isRegularFile(path)||Files.getLastModifiedTime(path).toMillis()<started)continue;
                if(Files.size(path)>1024*1024)throw new IllegalStateException("oversized recipe manager export");
                var node=new ClassNode();new ClassReader(Files.readAllBytes(path)).accept(node,ClassReader.SKIP_DEBUG|ClassReader.SKIP_FRAMES);
                MolecularTokenContract.getterShape=validate(node);
                MolecularTokenContract.getterReason=MolecularTokenContract.getterShape?"current VM final export: native getter and mapper":"final getter or mapper changed; native fallback";
                return;
            }catch(Exception unsupported){MolecularTokenContract.getterReason="export inspection unavailable: "+unsupported.getClass().getSimpleName();return;}
        }
        MolecularTokenContract.getterReason="current VM filtered export missing; native fallback";
    }
    static boolean validate(ClassNode node){
        if(!node.name.equals("net/minecraft/world/item/crafting/RecipeManager"))return false;
        MethodNode getter=null;
        for(String name:java.util.List.of("m_44051_","getRecipes")){
            for(var candidate:node.methods)if(candidate.name.equals(name)&&candidate.desc.equals("()Ljava/util/Collection;"))getter=candidate;
            if(getter!=null)break;
        }
        if(getter==null||!shape(getter,false)||!getter.tryCatchBlocks.isEmpty())return false;
        int mappers=0;
        for(var instruction:getter.instructions)if(instruction instanceof InvokeDynamicInsnNode dynamic)
            for(Object argument:dynamic.bsmArgs)if(argument instanceof Handle handle){
                if(!handle.getOwner().equals(node.name)||handle.getTag()!=Opcodes.H_INVOKESTATIC||!handle.getDesc().equals("(Ljava/util/Map;)Ljava/util/stream/Stream;"))return false;
                MethodNode mapper=null;for(var method:node.methods)if(method.name.equals(handle.getName())&&method.desc.equals(handle.getDesc()))mapper=method;
                if(mapper==null||!mapper.tryCatchBlocks.isEmpty()||!shape(mapper,true))return false;mappers++;
            }
        return mappers==1;
    }
    static boolean standardLambda(InvokeDynamicInsnNode call) {
        var bootstrap=call.bsm;
        return bootstrap.getTag()==Opcodes.H_INVOKESTATIC&&!bootstrap.isInterface()
                &&bootstrap.getOwner().equals("java/lang/invoke/LambdaMetafactory")
                &&bootstrap.getName().equals("metafactory")
                &&bootstrap.getDesc().equals("(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;Ljava/lang/invoke/MethodType;Ljava/lang/invoke/MethodHandle;Ljava/lang/invoke/MethodType;)Ljava/lang/invoke/CallSite;")
                &&call.bsmArgs.length==3&&call.bsmArgs[0] instanceof Type&&call.bsmArgs[1] instanceof Handle&&call.bsmArgs[2] instanceof Type;
    }
    private static boolean shape(org.objectweb.asm.tree.MethodNode method,boolean mapper) {
        if((method.access&Opcodes.ACC_SYNCHRONIZED)!=0)return false;
        var code=MolecularReplayShape.code(method);
        int[] expectedOpcodes=mapper?new int[]{Opcodes.ALOAD,Opcodes.INVOKEINTERFACE,Opcodes.INVOKEINTERFACE,Opcodes.ARETURN}
                :new int[]{Opcodes.ALOAD,Opcodes.GETFIELD,Opcodes.INVOKEINTERFACE,Opcodes.INVOKEINTERFACE,Opcodes.INVOKEDYNAMIC,Opcodes.INVOKEINTERFACE,Opcodes.INVOKESTATIC,Opcodes.INVOKEINTERFACE,Opcodes.CHECKCAST,Opcodes.ARETURN};
        if(code.size()!=expectedOpcodes.length)return false;
        for(int i=0;i<expectedOpcodes.length;i++)if(code.get(i).getOpcode()!=expectedOpcodes[i])return false;
        var calls=new java.util.ArrayList<String>();int fields=0,dynamic=0;
        for(var instruction:method.instructions){
            int opcode=instruction.getOpcode();if(opcode<0)continue;
            if(instruction instanceof org.objectweb.asm.tree.MethodInsnNode call){calls.add(call.owner+"."+call.name+call.desc);continue;}
            if(instruction instanceof org.objectweb.asm.tree.FieldInsnNode field){
                if(mapper||opcode!=org.objectweb.asm.Opcodes.GETFIELD||!field.owner.equals("net/minecraft/world/item/crafting/RecipeManager")||!field.desc.equals("Ljava/util/Map;")||!(field.name.equals("recipes")||field.name.equals("f_44007_")))return false;
                fields++;continue;
            }
            if(instruction instanceof org.objectweb.asm.tree.InvokeDynamicInsnNode call){
                if(mapper||!call.name.equals("apply")||!call.desc.equals("()Ljava/util/function/Function;")||!standardLambda(call))return false;
                dynamic++;continue;
            }
            if(instruction instanceof org.objectweb.asm.tree.VarInsnNode variable){if(opcode!=org.objectweb.asm.Opcodes.ALOAD||variable.var!=0)return false;continue;}
            if(opcode==org.objectweb.asm.Opcodes.ARETURN)continue;
            if(instruction instanceof org.objectweb.asm.tree.TypeInsnNode cast&&opcode==org.objectweb.asm.Opcodes.CHECKCAST&&cast.desc.equals("java/util/Collection")&&!mapper)continue;
            return false;
        }
        var expected=new java.util.ArrayList<String>(java.util.List.of("java/util/Map.values()Ljava/util/Collection;","java/util/Collection.stream()Ljava/util/stream/Stream;"));
        if(!mapper)expected.addAll(java.util.List.of("java/util/stream/Stream.flatMap(Ljava/util/function/Function;)Ljava/util/stream/Stream;","java/util/stream/Collectors.toSet()Ljava/util/stream/Collector;","java/util/stream/Stream.collect(Ljava/util/stream/Collector;)Ljava/lang/Object;"));
        return fields==(mapper?0:1)&&dynamic==(mapper?0:1)&&calls.equals(expected);
    }
    private RecipeGetterShape(){}
}
