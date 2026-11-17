package net.nestworld.compat.ae2.glue;

import java.util.*;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;

/** Read-only proof over the final transformed MM class; unknown observers/wrappers refuse tokens. */
final class MolecularReplayShape {
    static String detail="not evaluated";
    static List<AbstractInsnNode> code(MethodNode method){var result=new ArrayList<AbstractInsnNode>();for(var instruction:method.instructions)if(instruction.getOpcode()>=0)result.add(instruction);return result;}
    static MethodNode method(ClassNode node,String name,String desc){for(var method:node.methods)if(method.name.equals(name)&&method.desc.equals(desc))return method;return null;}
    static boolean validate(ClassNode node){
        int reads=0,writes=0,operationCalls=0,variable=-1,writeVariable=-2,definitions=0;MethodNode decode=null;boolean valid=true;
        for(var field:node.fields)if(field.name.equals("decodedRecipes")){definitions++;if((field.access&Opcodes.ACC_PRIVATE)==0||!field.desc.equals("Ljava/util/Collection;"))valid=false;}
        for(var owner:node.methods){var instructions=code(owner);
            for(int i=0;i<instructions.size();i++){
                var instruction=instructions.get(i);
                if(instruction instanceof MethodInsnNode call&&call.owner.equals("com/llamalad7/mixinextras/injector/wrapoperation/Operation")&&call.name.equals("call"))operationCalls++;
                if(!(instruction instanceof FieldInsnNode field)||!field.owner.equals(node.name)||!field.name.equals("decodedRecipes"))continue;
                if(!owner.name.equals("decode")||!owner.desc.equals("(I)Lappeng/api/crafting/IPatternDetails;"))valid=false;decode=owner;
                if(field.getOpcode()==Opcodes.GETFIELD){
                    reads++;if(i+2>=instructions.size()||!(instructions.get(i+1) instanceof VarInsnNode load)||load.getOpcode()!=Opcodes.ALOAD||(instructions.get(i+2).getOpcode()!=Opcodes.IF_ACMPEQ&&instructions.get(i+2).getOpcode()!=Opcodes.IF_ACMPNE)){valid=false;continue;}
                    variable=load.var;
                }else if(field.getOpcode()==Opcodes.PUTFIELD){writes++;if(i==0||!(instructions.get(i-1) instanceof VarInsnNode load)||load.getOpcode()!=Opcodes.ALOAD)valid=false;else writeVariable=load.var;}
                else valid=false;
            }
        }
        detail="reads="+reads+" writes="+writes+" operationCalls="+operationCalls+" var="+variable;
        if(!valid||definitions!=1||reads!=1||writes!=1||operationCalls!=1||decode==null||variable<0||writeVariable!=variable)return false;
        int stores=0,loads=0;var instructions=code(decode);
        for(int i=0;i<instructions.size();i++)if(instructions.get(i) instanceof VarInsnNode local&&local.var==variable){
            if(local.getOpcode()==Opcodes.ALOAD)loads++;
            else if(local.getOpcode()==Opcodes.ASTORE){
                stores++;if(i<2||!(instructions.get(i-1) instanceof MethodInsnNode producer)||!producer.owner.equals(node.name)||!producer.name.endsWith("$nw$freshIdentity")||!producer.desc.equals("(Lnet/minecraft/world/item/crafting/RecipeManager;Lcom/llamalad7/mixinextras/injector/wrapoperation/Operation;)Ljava/util/Collection;")||!(instructions.get(i-2) instanceof InvokeDynamicInsnNode factory)||!factory.desc.endsWith("Lcom/llamalad7/mixinextras/injector/wrapoperation/Operation;")||!RecipeGetterShape.standardLambda(factory)){detail+=" producer not direct own wrapper";return false;}
                MethodNode handler=method(node,producer.name,producer.desc);if(handler==null||!handler(node,handler)){detail+=" handler changed";return false;}
                int impl=0;for(Object arg:factory.bsmArgs)if(arg instanceof Handle handle){
                    if(!handle.getOwner().equals(node.name)||!nativeOperation(node,handle)){detail+=" operation not native-only";return false;}impl++;
                }
                if(impl!=1)return false;
            }else return false;
        }
        detail+=" stores="+stores+" loads="+loads;return stores==1&&loads==2;
    }
    static boolean handler(ClassNode node,MethodNode handler){
        if(!handler.tryCatchBlocks.isEmpty()||(handler.access&Opcodes.ACC_SYNCHRONIZED)!=0)return false;
        var instructions=code(handler);int base=(handler.access&Opcodes.ACC_STATIC)==0?1:0;
        if(instructions.size()!=6)return false;
        for(int i=0;i<3;i++)if(!(instructions.get(i) instanceof VarInsnNode load)||load.getOpcode()!=Opcodes.ALOAD||load.var!=base+(i==1?1:0))return false;
        if(!(instructions.get(3) instanceof InvokeDynamicInsnNode factory)||!RecipeGetterShape.standardLambda(factory)||!factory.desc.equals("(Lcom/llamalad7/mixinextras/injector/wrapoperation/Operation;Lnet/minecraft/world/item/crafting/RecipeManager;)Ljava/util/function/Supplier;"))return false;
        if(!(instructions.get(4) instanceof MethodInsnNode call)||call.getOpcode()!=Opcodes.INVOKESTATIC||!call.owner.equals("net/nestworld/compat/ae2/glue/MolecularRecipeTokens")||!call.name.equals("read")||!call.desc.equals("(Lnet/minecraft/world/item/crafting/RecipeManager;Ljava/util/function/Supplier;)Ljava/util/Collection;")||instructions.get(5).getOpcode()!=Opcodes.ARETURN)return false;
        int impl=0;for(Object arg:factory.bsmArgs)if(arg instanceof Handle handle){
            MethodNode supplier=method(node,handle.getName(),handle.getDesc());if(!handle.getOwner().equals(node.name)||handle.getTag()!=Opcodes.H_INVOKESTATIC||!handle.getDesc().equals("(Lcom/llamalad7/mixinextras/injector/wrapoperation/Operation;Lnet/minecraft/world/item/crafting/RecipeManager;)Ljava/util/Collection;")||supplier==null||!supplier(supplier))return false;impl++;
        }
        return impl==1;
    }
    static boolean supplier(MethodNode supplier){
        var instructions=code(supplier);if((supplier.access&Opcodes.ACC_SYNCHRONIZED)!=0||(supplier.access&Opcodes.ACC_STATIC)==0||instructions.size()!=10||!supplier.tryCatchBlocks.isEmpty())return false;
        int[] ops={Opcodes.ALOAD,Opcodes.ICONST_1,Opcodes.ANEWARRAY,Opcodes.DUP,Opcodes.ICONST_0,Opcodes.ALOAD,Opcodes.AASTORE,Opcodes.INVOKEINTERFACE,Opcodes.CHECKCAST,Opcodes.ARETURN};
        for(int i=0;i<ops.length;i++)if(instructions.get(i).getOpcode()!=ops[i])return false;
        return ((VarInsnNode)instructions.get(0)).var==0&&((VarInsnNode)instructions.get(5)).var==1&&((TypeInsnNode)instructions.get(2)).desc.equals("java/lang/Object")&&((TypeInsnNode)instructions.get(8)).desc.equals("java/util/Collection")&&((MethodInsnNode)instructions.get(7)).owner.equals("com/llamalad7/mixinextras/injector/wrapoperation/Operation")&&((MethodInsnNode)instructions.get(7)).name.equals("call")&&((MethodInsnNode)instructions.get(7)).desc.equals("([Ljava/lang/Object;)Ljava/lang/Object;");
    }
    static boolean nativeOperation(ClassNode node,Handle handle){
        MethodNode root=method(node,handle.getName(),handle.getDesc());if(root==null)return false;
        var locals=new HashMap<Integer,String>();int index=0;
        if((root.access&Opcodes.ACC_STATIC)==0)locals.put(index++,"host");
        for(Type argument:Type.getArgumentTypes(root.desc)){
            if(argument.getDescriptor().equals("[Ljava/lang/Object;"))locals.put(index++,"args");
            else if(argument.getSort()==Type.OBJECT&&argument.getInternalName().equals(node.name))locals.put(index++,"host");
            else return false;
        }
        return forward(node,root,locals,new HashSet<>())==1;
    }
    static int forward(ClassNode node,MethodNode method,Map<Integer,String> locals,Set<String> seen){
        if((method.access&Opcodes.ACC_SYNCHRONIZED)!=0||!method.tryCatchBlocks.isEmpty()||!seen.add(method.name+method.desc)||seen.size()>5)return -1;
        var stack=new ArrayList<String>();int nativeCalls=0;boolean returned=false;
        try {
            for(var instruction:code(method)){
                if(returned)return -1;int op=instruction.getOpcode();
                if(instruction instanceof VarInsnNode load&&op==Opcodes.ALOAD){String value=locals.get(load.var);if(value==null)return -1;stack.add(value);continue;}
                if(op==Opcodes.ICONST_0){stack.add("zero");continue;}
                if(instruction instanceof IntInsnNode number&&op==Opcodes.BIPUSH&&(number.operand==0||number.operand==1)){stack.add(number.operand==0?"zero":"one");continue;}
                if(instruction instanceof LdcInsnNode literal&&literal.cst.equals("[net.minecraft.world.item.crafting.RecipeManager]")){stack.add("manager-types");continue;}
                if(op==Opcodes.DUP){stack.add(stack.get(stack.size()-1));continue;}
                if(op==Opcodes.SWAP){String a=pop(stack),b=pop(stack);stack.add(a);stack.add(b);continue;}
                if(op==Opcodes.POP){pop(stack);continue;}
                if(op==Opcodes.AALOAD){if(!pop(stack).equals("zero")||!pop(stack).equals("args"))return -1;stack.add("manager");continue;}
                if(instruction instanceof TypeInsnNode cast&&op==Opcodes.CHECKCAST){
                    String wanted=cast.desc.equals("net/minecraft/world/item/crafting/RecipeManager")?"manager":cast.desc.equals("java/util/Collection")?"result":"unsupported";
                    if(stack.isEmpty()||!stack.get(stack.size()-1).equals(wanted))return -1;continue;
                }
                if(instruction instanceof MethodInsnNode call){
                    if(op==Opcodes.INVOKESTATIC&&call.owner.equals("com/llamalad7/mixinextras/injector/wrapoperation/WrapOperationRuntime")&&call.name.equals("checkArgumentCount")&&call.desc.equals("([Ljava/lang/Object;ILjava/lang/String;)V")){
                        if(!pop(stack).equals("manager-types")||!pop(stack).equals("one")||!pop(stack).equals("args"))return -1;continue;
                    }
                    if(call.owner.equals("net/minecraft/world/item/crafting/RecipeManager")&&call.name.equals("m_44051_")&&call.desc.equals("()Ljava/util/Collection;")){
                        if(op!=Opcodes.INVOKEVIRTUAL||!pop(stack).equals("manager"))return -1;nativeCalls++;stack.add("result");continue;
                    }
                    if(!call.owner.equals(node.name))return -1;MethodNode child=method(node,call.name,call.desc);if(child==null)return -1;
                    Type[] arguments=Type.getArgumentTypes(call.desc);var values=new String[arguments.length];for(int i=arguments.length-1;i>=0;i--)values[i]=pop(stack);
                    var childLocals=new HashMap<Integer,String>();int position=0;
                    if(op!=Opcodes.INVOKESTATIC){if(!pop(stack).equals("host"))return -1;childLocals.put(position++,"host");}
                    for(int i=0;i<arguments.length;i++){
                        String descriptor=arguments[i].getDescriptor();String wanted=descriptor.equals("[Ljava/lang/Object;")?"args":descriptor.equals("Lnet/minecraft/world/item/crafting/RecipeManager;")?"manager":descriptor.equals("L"+node.name+";")?"host":"unsupported";
                        if(!values[i].equals(wanted))return -1;childLocals.put(position++,wanted);
                    }
                    int calls=forward(node,child,childLocals,new HashSet<>(seen));if(calls!=1)return -1;nativeCalls++;stack.add("result");continue;
                }
                if(op==Opcodes.ARETURN){if(stack.size()!=1||!pop(stack).equals("result"))return -1;returned=true;continue;}
                return -1;
            }
        }catch(IndexOutOfBoundsException malformed){return -1;}
        return returned&&nativeCalls==1?1:-1;
    }
    static String pop(List<String> stack){return stack.remove(stack.size()-1);}
    static List<String> render(MethodNode method){
        var result=new ArrayList<String>();for(var instruction:code(method)){
            String text=Integer.toString(instruction.getOpcode());
            if(instruction instanceof VarInsnNode value)text+=" v"+value.var;
            else if(instruction instanceof MethodInsnNode value)text+=" m"+value.owner+"."+value.name+value.desc;
            else if(instruction instanceof FieldInsnNode value)text+=" f"+value.owner+"."+value.name+value.desc;
            else if(instruction instanceof InvokeDynamicInsnNode value)text+=" dynamic "+value.name+value.desc+" bootstrap="+value.bsm+" args="+Arrays.toString(value.bsmArgs);
            else if(instruction instanceof TypeInsnNode value)text+=" type="+value.desc;
            else if(instruction instanceof IntInsnNode value)text+=" int="+value.operand;
            else if(instruction instanceof LdcInsnNode value)text+=" const="+value.cst;
            result.add(text);
        }return result;
    }
    private MolecularReplayShape(){}
}
