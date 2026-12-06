package practice.bridge;

import static practice.core.JsonData.map;
import java.io.*;
import java.lang.reflect.*;
import java.util.*;
import java.util.concurrent.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.AbstractClientPlayer;
import net.minecraft.client.entity.EntityOtherPlayerMP;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.client.settings.GameSettings;
import net.minecraft.entity.*;
import net.minecraft.entity.item.EntityArmorStand;
import net.minecraft.entity.item.EntityItem;
import net.minecraft.entity.item.EntityXPOrb;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.projectile.EntityArrow;
import net.minecraft.entity.projectile.EntityFireball;
import net.minecraft.entity.projectile.EntityFishHook;
import net.minecraft.entity.projectile.EntityThrowable;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.util.*;

/** Deliberately selected game fields; never session/account or arbitrary reflection dumps. */
final class GameObservations {
    private static final Properties names=new Properties();
    private static final ClassValue<Map<String,Optional<Field>>> fields=new ClassValue<Map<String,Optional<Field>>>(){
        @Override protected Map<String,Optional<Field>> computeValue(Class<?> type){return new ConcurrentHashMap<>();}
    };
    static final ClassValue<String> SIMPLE_NAME=new ClassValue<String>(){
        @Override protected String computeValue(Class<?> type){return type.getSimpleName();}
    };
    static{try(InputStream in=GameObservations.class.getResourceAsStream("/practice/field-names.properties")){if(in!=null)names.load(in);}catch(IOException e){throw new ExceptionInInitializerError(e);}}

    private static final Field F_IS_IN_WEB=find(Entity.class,"isInWeb");
    private static final Field F_LAST_DAMAGE=find(EntityLivingBase.class,"lastDamage");
    private static final Field F_JUMP_TICKS=find(EntityLivingBase.class,"jumpTicks");
    private static final Field F_OTHER_ROT_INC=find(EntityOtherPlayerMP.class,"otherPlayerMPPosRotationIncrements");
    private static final Field F_OTHER_X=find(EntityOtherPlayerMP.class,"otherPlayerMPX");
    private static final Field F_OTHER_Y=find(EntityOtherPlayerMP.class,"otherPlayerMPY");
    private static final Field F_OTHER_Z=find(EntityOtherPlayerMP.class,"otherPlayerMPZ");
    private static final Field F_OTHER_YAW=find(EntityOtherPlayerMP.class,"otherPlayerMPYaw");
    private static final Field F_OTHER_PITCH=find(EntityOtherPlayerMP.class,"otherPlayerMPPitch");
    private static final Field F_SERVER_SPRINT=find(EntityPlayerSP.class,"serverSprintState");
    private static final Field F_LEFT_CLICK=find(Minecraft.class,"leftClickCounter");
    private static final Field F_RIGHT_DELAY=find(Minecraft.class,"rightClickDelayTimer");

    private static final class CachedItem {
        final Item item;
        final int count,damage,tagSize;
        final NBTTagCompound tag;
        final String encoded;
        CachedItem(Item item,int count,int damage,NBTTagCompound tag,int tagSize,String encoded){
            this.item=item;this.count=count;this.damage=damage;this.tag=tag;this.tagSize=tagSize;this.encoded=encoded;
        }
    }
    private static final IdentityHashMap<ItemStack,CachedItem> itemCache=new IdentityHashMap<>(64);

    private static Field find(Class<?> type,String name){return lookup(type,name).orElse(null);}
    static Object field(Object object,String name){
        if(object==null)return null;
        Field f=lookup(object.getClass(),name).orElse(null);
        return f==null?null:read(f,object);
    }
    private static Optional<Field> lookup(Class<?> type,String name){
        return fields.get(type).computeIfAbsent(name,key->{
            for(Class<?> c=type;c!=null;c=c.getSuperclass())for(Field candidate:c.getDeclaredFields())
                if(candidate.getName().equals(key)||names.getProperty(candidate.getName(),"").equals(key)){
                    candidate.setAccessible(true);
                    return Optional.of(candidate);
                }
            return Optional.empty();
        });
    }
    private static Object read(Field f,Object object){
        if(f==null)return null;
        try{return f.get(object);}catch(IllegalAccessException e){return null;}
    }
    private static void putReflected(Map<String,Object> out,String key,Field f,Object target){
        Object v=read(f,target);
        if(v instanceof Number||v instanceof Boolean)out.put(key,v);
    }

    static Map<String,Object> entity(Entity e){
        Map<String,Object> out=new LinkedHashMap<>(64);
        out.put("id",e.func_145782_y());
        out.put("kind",SIMPLE_NAME.get(e.getClass()));
        out.put("pos",Arrays.asList(e.field_70165_t,e.field_70163_u,e.field_70161_v));
        out.put("previous",Arrays.asList(e.field_70169_q,e.field_70167_r,e.field_70166_s));
        out.put("motion",Arrays.asList(e.field_70159_w,e.field_70181_x,e.field_70179_y));
        out.put("yaw",e.field_70177_z);
        out.put("pitch",e.field_70125_A);
        out.put("ground",e.field_70122_E);
        out.put("sprinting",e.func_70051_ag());
        out.put("sneaking",e.func_70093_af());
        out.put("age",e.field_70173_aa);
        out.put("border",e.func_70111_Y());
        AxisAlignedBB box=e.func_174813_aQ();
        out.put("box",Arrays.asList(box.field_72340_a,box.field_72338_b,box.field_72339_c,box.field_72336_d,box.field_72337_e,box.field_72334_f));

        // Direct SRG reads for Entity public fields.
        out.put("fallDistance",e.field_70143_R);
        out.put("width",e.field_70130_N);
        out.put("height",e.field_70131_O);
        out.put("stepHeight",e.field_70138_W);
        out.put("isCollidedHorizontally",e.field_70123_F);
        out.put("isCollidedVertically",e.field_70124_G);
        putReflected(out,"isInWeb",F_IS_IN_WEB,e);
        out.put("hurtResistantTime",e.field_70172_ad);
        out.put("serverPosX",e.field_70118_ct);
        out.put("serverPosY",e.field_70117_cu);
        out.put("serverPosZ",e.field_70116_cv);
        out.put("isAirBorne",e.field_70160_al);
        out.put("noClip",e.field_70145_X);

        if(e instanceof EntityLivingBase){
            EntityLivingBase l=(EntityLivingBase)e;
            out.put("hurtTime",l.field_70737_aN);
            out.put("maxHurtResistantTime",l.field_70771_an);
            putReflected(out,"lastDamage",F_LAST_DAMAGE,l);
            out.put("swingProgress",l.field_70733_aJ);
            out.put("prevSwingProgress",l.field_70732_aI);
            out.put("swingProgressInt",l.field_110158_av);
            out.put("rotationYawHead",l.field_70759_as);
            out.put("prevRotationYawHead",l.field_70758_at);
            out.put("renderYawOffset",l.field_70761_aq);
            out.put("prevRenderYawOffset",l.field_70760_ar);
            putReflected(out,"jumpTicks",F_JUMP_TICKS,l);
            out.put("jumpMovementFactor",l.field_70747_aH);
            out.put("isSwingInProgress",l.field_82175_bq);
            out.put("limbSwing",l.field_70754_ba);
            out.put("limbSwingAmount",l.field_70721_aZ);
            out.put("prevLimbSwingAmount",l.field_70722_aY);
            out.put("health",l.func_110143_aJ());
            out.put("eye_height",l.func_70047_e());
        }
        if(e instanceof EntityOtherPlayerMP){
            putReflected(out,"otherPlayerMPPosRotationIncrements",F_OTHER_ROT_INC,e);
            putReflected(out,"otherPlayerMPX",F_OTHER_X,e);
            putReflected(out,"otherPlayerMPY",F_OTHER_Y,e);
            putReflected(out,"otherPlayerMPZ",F_OTHER_Z,e);
            putReflected(out,"otherPlayerMPYaw",F_OTHER_YAW,e);
            putReflected(out,"otherPlayerMPPitch",F_OTHER_PITCH,e);
        }
        if(e instanceof EntityPlayer){
            EntityPlayer p=(EntityPlayer)e;
            out.put("uuid",p.func_110124_au().toString());
            out.put("name",p.func_70005_c_());
            if(p instanceof AbstractClientPlayer&&Minecraft.func_71410_x().func_147114_u()!=null)
                ReplaySkins.captureAppearance(out,(AbstractClientPlayer)p);
            if(p instanceof EntityPlayerSP){
                EntityPlayerSP local=(EntityPlayerSP)p;
                out.put("sprintingTicksLeft",local.field_71157_e);
                putReflected(out,"serverSprintState",F_SERVER_SPRINT,local);
                out.put("hand_yaw_offset",MathHelper.func_76142_g(local.field_70177_z-local.field_71154_f));
                out.put("hand_pitch_offset",local.field_70125_A-local.field_71155_g);
            }
            out.put("blocking",p.func_70632_aY());
            out.put("using_item",p.func_71039_bw());
            out.put("use_ticks",p.func_71052_bv());
            out.put("use_elapsed_ticks",p.func_71057_bx());
            ItemStack held=p.func_70694_bm();
            out.put("held",item(held));
            out.put("slot",p.field_71071_by.field_70461_c);
            out.put("held_item_id",held==null?0:Item.func_150891_b(held.func_77973_b()));
            EntityFishHook hook=p.field_71104_cf;
            if(hook!=null)out.put("fish_hook",map("id",hook.func_145782_y(),"x",hook.field_70165_t,"y",hook.field_70163_u,"z",hook.field_70161_v));
            out.put("food",p.func_71024_bL().func_75116_a());
            out.put("saturation",p.func_71024_bL().func_75115_e());
            out.put("armor_points",p.func_70658_aO());
            ItemStack[] armorSlots=p.field_71071_by.field_70460_b;
            List<Object> armor=new ArrayList<>(armorSlots.length);
            for(ItemStack stack:armorSlots)armor.add(item(stack));
            out.put("armor",armor);
            if(p instanceof EntityPlayerSP){
                MovementInput input=((EntityPlayerSP)p).field_71158_b;
                if(input!=null){
                    Map<String,Object> movement=new LinkedHashMap<>(8);
                    movement.put("moveForward",input.field_78900_b);
                    movement.put("moveStrafe",input.field_78902_a);
                    movement.put("jump",input.field_78901_c);
                    movement.put("sneak",input.field_78899_d);
                    out.put("movement_input",movement);
                }
            }
        }
        return out;
    }

    private static Object item(ItemStack stack){
        if(stack==null)return null;
        Item it=stack.func_77973_b();
        int count=stack.field_77994_a;
        int damage=stack.func_77960_j();
        NBTTagCompound tag=stack.func_77978_p();
        int tagSize=tag==null?-1:tag.func_150296_c().size();
        CachedItem cached=itemCache.get(stack);
        if(cached!=null&&cached.item==it&&cached.count==count&&cached.damage==damage&&cached.tag==tag&&cached.tagSize==tagSize)
            return cached.encoded;
        NBTTagCompound out=new NBTTagCompound();
        stack.func_77955_b(out);
        String encoded=out.toString();
        if(itemCache.size()>=256)itemCache.clear();
        itemCache.put(stack,new CachedItem(it,count,damage,tag,tagSize,encoded));
        return encoded;
    }

    static Map<String,Object> ray(Minecraft mc){
        MovingObjectPosition r=mc.field_71476_x;if(r==null)return map("type","none");
        Map<String,Object> out=map("type",r.field_72313_a.name(),"entity",r.field_72308_g==null?null:r.field_72308_g.func_145782_y());
        if(r.field_72307_f!=null)out.put("point",Arrays.asList(r.field_72307_f.field_72450_a,r.field_72307_f.field_72448_b,r.field_72307_f.field_72449_c));return out;
    }

    static Map<String,Object> state(Minecraft mc,boolean allEntities){return state(mc,allEntities,false);}

    static Map<String,Object> state(Minecraft mc,boolean allEntities,boolean remoteCombatOnly){
        long beginMs=System.currentTimeMillis(),beginNs=System.nanoTime();
        Map<String,Object> out=new LinkedHashMap<>(16);
        out.put("self",mc.field_71439_g==null?null:entity(mc.field_71439_g));
        out.put("ray",ray(mc));
        out.put("screen",mc.field_71462_r==null?null:SIMPLE_NAME.get(mc.field_71462_r.getClass()));
        out.put("left_click_counter",read(F_LEFT_CLICK,mc));
        out.put("right_click_delay",read(F_RIGHT_DELAY,mc));
        GameSettings gs=mc.field_71474_y;
        Map<String,Object> settings=new LinkedHashMap<>(8);
        if(gs!=null){
            settings.put("fovSetting",gs.field_74334_X);
            settings.put("mouseSensitivity",gs.field_74341_c);
            settings.put("thirdPersonView",gs.field_74320_O);
            settings.put("viewBobbing",gs.field_74336_f);
            settings.put("smoothCamera",gs.field_74326_T);
            settings.put("renderDistanceChunks",gs.field_151451_c);
        }
        out.put("camera_settings",settings);
        if(mc.field_71441_e!=null && allEntities){
            if(remoteCombatOnly){
                // Prioritize players and combat entities so lobby armor-stand holograms do not bloat captures or push players past the cap.
                List<Object> entities=new ArrayList<>(32);
                int limit=64;
                for(Object object:mc.field_71441_e.field_73010_i){
                    if(entities.size()==limit){out.put("entities_truncated",true);break;}
                    entities.add(entity((Entity)object));
                }
                if(entities.size()<limit){
                    for(Object object:mc.field_71441_e.field_72996_f){
                        Entity ent=(Entity)object;
                        if(ent instanceof EntityPlayer||ent instanceof EntityArmorStand||ent instanceof EntityItem||ent instanceof EntityXPOrb)continue;
                        if(!(ent instanceof EntityArrow||ent instanceof EntityFishHook||ent instanceof EntityThrowable||ent instanceof EntityFireball||ent instanceof EntityLivingBase))continue;
                        if(entities.size()==limit){out.put("entities_truncated",true);break;}
                        entities.add(entity(ent));
                    }
                }
                out.put("entities",entities);
            }else{
                List<Object> entities=new ArrayList<>(Math.min(128,mc.field_71441_e.field_72996_f.size()));
                for(Object object:mc.field_71441_e.field_72996_f){if(entities.size()==128){out.put("entities_truncated",true);break;}entities.add(entity((Entity)object));}
                out.put("entities",entities);
            }
        }
        out.put("sample_begin_ms",beginMs);out.put("sample_begin_ns",beginNs);out.put("sample_end_ms",System.currentTimeMillis());out.put("sample_end_ns",System.nanoTime());
        return out;
    }

    // Small live messages contain the duel participants. Full local recordings
    // retain every loaded entity up to the explicitly recorded snapshot limit.
    static Map<String,Object> telemetry(Minecraft mc,Object names){
        Map<String,Object> out=state(mc,false,false);
        if(names instanceof List && mc.field_71441_e!=null)for(Object object:mc.field_71441_e.field_73010_i){
            EntityPlayer p=(EntityPlayer)object;
            if(p!=mc.field_71439_g&&!p.field_70128_L&&mc.field_71441_e.func_73045_a(p.func_145782_y())==p&&((List<?>)names).contains(p.func_70005_c_())){out.put("opponent",entity(p));break;}
        }
        out.put("sample_end_ms",System.currentTimeMillis());out.put("sample_end_ns",System.nanoTime());return out;
    }
    static Map<String,Object> replayView(Minecraft mc,Object names,float partial){
        Map<String,Object> out=telemetry(mc,names);out.put("partial_ticks",partial);
        if(mc.field_71439_g!=null)renderPose(out.get("self"),mc.field_71439_g,partial);
        if(names instanceof List&&mc.field_71441_e!=null)for(Object o:mc.field_71441_e.field_73010_i){EntityPlayer p=(EntityPlayer)o;if(p!=mc.field_71439_g&&!p.field_70128_L&&mc.field_71441_e.func_73045_a(p.func_145782_y())==p&&((List<?>)names).contains(p.func_70005_c_())){renderPose(out.get("opponent"),p,partial);break;}}
        return out;
    }
    /** Own local entities only, no lab identity/link needed. Target identity stays
     * explicit because the crosshair/nearest target can change during a session. */
    static Map<String,Object> remoteReplayView(Minecraft mc,float partial){
        java.util.List<String> names=new java.util.ArrayList<>(1);
        if(mc.field_71476_x!=null&&mc.field_71476_x.field_72308_g instanceof EntityPlayer){EntityPlayer p=(EntityPlayer)mc.field_71476_x.field_72308_g;if(p!=mc.field_71439_g)names.add(p.func_70005_c_());}
        if(names.isEmpty()&&mc.field_71441_e!=null&&mc.field_71439_g!=null){EntityPlayer target=null;double best=36;
            for(Object o:mc.field_71441_e.field_73010_i){EntityPlayer p=(EntityPlayer)o;if(p==mc.field_71439_g||p.field_70128_L)continue;double dx=p.field_70165_t-mc.field_71439_g.field_70165_t,dy=p.field_70163_u-mc.field_71439_g.field_70163_u,dz=p.field_70161_v-mc.field_71439_g.field_70161_v,d=dx*dx+dy*dy+dz*dz;if(d<best){best=d;target=p;}}
            if(target!=null)names.add(target.func_70005_c_());}
        Map<String,Object> out=replayView(mc,names,partial);out.put("target_names",names);out.put("source_scope","own-client; no server or opponent POV");return out;
    }
    @SuppressWarnings("unchecked") private static void renderPose(Object value,Entity e,float t){if(!(value instanceof Map))return;Map<String,Object> m=(Map<String,Object>)value;
        m.put("render",Arrays.asList(e.field_70142_S+(e.field_70165_t-e.field_70142_S)*t,e.field_70137_T+(e.field_70163_u-e.field_70137_T)*t,e.field_70136_U+(e.field_70161_v-e.field_70136_U)*t));
        m.put("render_yaw",e.field_70126_B+(e.field_70177_z-e.field_70126_B)*t);m.put("render_pitch",e.field_70127_C+(e.field_70125_A-e.field_70127_C)*t);
    }
}
