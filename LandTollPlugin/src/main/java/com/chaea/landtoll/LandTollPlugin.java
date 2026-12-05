package com.chaea.landtoll;

import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.command.*;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.player.*;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import java.io.*;
import java.util.*;

public final class LandTollPlugin extends JavaPlugin implements Listener {
    private final Map<String, Land> lands = new HashMap<>();
    private final Map<UUID, Integer> pending = new HashMap<>();
    private File dataFile;

    private record Land(UUID owner, int toll, Material material) {}
    private String key(Location l) { return l.getWorld().getName()+":"+l.getBlockX()+":"+l.getBlockY()+":"+l.getBlockZ(); }

    @Override public void onEnable() {
        saveDefaultConfig(); dataFile = new File(getDataFolder(), getConfig().getString("save-file", "lands.yml"));
        loadLands(); getServer().getPluginManager().registerEvents(this, this);
        Objects.requireNonNull(getCommand("땅")).setExecutor(this::command);
    }
    @Override public void onDisable() { saveLands(); }

    private boolean command(CommandSender s, Command c, String label, String[] a) {
        if (a.length == 1 && a[0].equalsIgnoreCase("초기화")) {
            if (!s.hasPermission("landtoll.admin")) { s.sendMessage("권한이 없습니다."); return true; }
            lands.clear(); saveLands(); s.sendMessage("모든 점령 데이터가 초기화되었습니다."); return true;
        }
        if (!(s instanceof Player p)) { s.sendMessage("플레이어만 사용할 수 있습니다."); return true; }
        if (a.length == 2 && a[0].equalsIgnoreCase("통행료")) {
            int toll; try { toll = Integer.parseInt(a[1]); } catch (NumberFormatException e) { p.sendMessage("숫자를 입력하세요."); return true; }
            if (toll < 0 || toll > 1000000) { p.sendMessage("통행료는 0~1,000,000 사이여야 합니다."); return true; }
            Location l=p.getLocation(); String k=key(l);
            Land land=lands.get(k); if (land==null || !land.owner().equals(p.getUniqueId())) { p.sendMessage("현재 위치의 땅을 소유하고 있지 않습니다."); return true; }
            lands.put(k,new Land(land.owner(),toll,land.material())); saveLands(); p.sendMessage("통행료를 "+toll+" 에메랄드로 설정했습니다."); return true;
        }
        if (a.length == 2 && a[0].equalsIgnoreCase("여기통행료")) {
            int toll; try { toll=Integer.parseInt(a[1]); } catch(NumberFormatException e) { p.sendMessage("숫자를 입력하세요."); return true; }
            if(toll<0 || toll>1000000){p.sendMessage("통행료는 0~1,000,000 사이여야 합니다.");return true;}
            Location l=p.getLocation(); Block b=l.getBlock().getRelative(0,-1,0); Land land=lands.get(key(b.getLocation()));
            if(land==null || !land.owner().equals(p.getUniqueId())){p.sendMessage("발밑 땅을 소유하고 있지 않습니다.");return true;}
            lands.put(key(b.getLocation()),new Land(land.owner(),toll,land.material()));saveLands();p.sendMessage("발밑 땅 통행료를 "+toll+" 에메랄드로 설정했습니다.");return true;
        }
        p.sendMessage("/땅 통행료 <금액> 또는 /땅 여기통행료 <금액>"); return true;
    }

    @EventHandler(ignoreCancelled=true)
    public void onMove(PlayerMoveEvent e) {
        if(e.getTo()==null || (e.getFrom().getBlockX()==e.getTo().getBlockX() && e.getFrom().getBlockY()==e.getTo().getBlockY() && e.getFrom().getBlockZ()==e.getTo().getBlockZ())) return;
        Player p=e.getPlayer(); Block floor=e.getTo().getBlock().getRelative(0,-1,0); Material m=floor.getType();
        if(!claimable(m)) return;
        String k=key(floor.getLocation()); Land land=lands.get(k);
        if(land==null) {
            Material color=Material.WHITE_CONCRETE;
            lands.put(k,new Land(p.getUniqueId(),getConfig().getInt("default-toll",1),color));
            floor.setType(color); saveLands(); p.sendActionBar("§a이 땅을 점령했습니다!"); return;
        }
        if(land.owner().equals(p.getUniqueId())) return;
        int toll=land.toll(); if(toll==0) return;
        int have=countEmeralds(p); int pay=Math.min(have,toll);
        if(pay>0) removeEmeralds(p,pay);
        if(pay>0) {
            Player owner=Bukkit.getPlayer(land.owner());
            if(owner!=null) giveOrDrop(owner,new ItemStack(Material.EMERALD,pay));
            else pending.merge(land.owner(),pay,Integer::sum);
        }
        if(pay<toll){e.setCancelled(true);p.sendActionBar("§c통행료 부족! "+pay+"/"+toll+" 에메랄드 차감");}
        else p.sendActionBar("§e통행료 "+toll+" 에메랄드 지급");
    }

    @EventHandler public void onJoin(PlayerJoinEvent e){int n=pending.getOrDefault(e.getPlayer().getUniqueId(),0);if(n>0){pending.remove(e.getPlayer().getUniqueId());giveOrDrop(e.getPlayer(),new ItemStack(Material.EMERALD,n));}}
    private boolean claimable(Material m){return m.isSolid() && !m.isAir() && !m.name().contains("LEAVES") && !m.name().contains("STAIRS") && !m.name().contains("SLAB") && !m.name().contains("CARPET") && !m.name().contains("CHEST") && !m.name().contains("TRAPDOOR") && !m.name().contains("FENCE") && !m.name().contains("DOOR") && m!=Material.BEDROCK && m!=Material.BARRIER && m!=Material.WATER && m!=Material.LAVA;}
    private int countEmeralds(Player p){int n=0;for(ItemStack i:p.getInventory().getContents())if(i!=null&&i.getType()==Material.EMERALD)n+=i.getAmount();return n;}
    private void removeEmeralds(Player p,int n){for(ItemStack i:p.getInventory().getContents()){if(n<=0)break;if(i!=null&&i.getType()==Material.EMERALD){int take=Math.min(n,i.getAmount());i.setAmount(i.getAmount()-take);n-=take;}}}
    private void giveOrDrop(Player p,ItemStack i){Map<Integer,ItemStack> left=p.getInventory().addItem(i);left.values().forEach(x->p.getWorld().dropItemNaturally(p.getLocation(),x));}
    private void loadLands(){if(!dataFile.exists())return;var y=org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(dataFile);for(String k:y.getKeys(false)){String o=y.getString(k+".owner");int t=y.getInt(k+".toll",1);String mat=y.getString(k+".material","WHITE_CONCRETE");try{lands.put(k,new Land(UUID.fromString(o),t,Material.valueOf(mat)));}catch(Exception ignored){}}}
    private void saveLands(){var y=new org.bukkit.configuration.file.YamlConfiguration();for(var e:lands.entrySet()){y.set(e.getKey()+".owner",e.getValue().owner().toString());y.set(e.getKey()+".toll",e.getValue().toll());y.set(e.getKey()+".material",e.getValue().material().name());}try{if(!getDataFolder().exists())getDataFolder().mkdirs();y.save(dataFile);}catch(IOException e){getLogger().severe("땅 저장 실패: "+e.getMessage());}}
}