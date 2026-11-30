package com.caea.nations;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.*;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.sql.*;
import java.util.*;

public final class CaeaNations extends JavaPlugin implements CommandExecutor, TabCompleter {
    private Connection db;

    @Override public void onEnable() {
        saveDefaultConfig();
        try {
            if (!getDataFolder().exists() && !getDataFolder().mkdirs()) throw new IllegalStateException("Cannot create plugin folder");
            Class.forName("org.sqlite.JDBC");
            db = DriverManager.getConnection("jdbc:sqlite:" + new File(getDataFolder(), "nations.db").getAbsolutePath());
            try (Statement s = db.createStatement()) {
                s.execute("PRAGMA journal_mode=WAL");
                s.execute("CREATE TABLE IF NOT EXISTS players(uuid TEXT PRIMARY KEY,name TEXT NOT NULL,balance REAL NOT NULL,nation TEXT,rank TEXT NOT NULL DEFAULT '시민')");
                s.execute("CREATE TABLE IF NOT EXISTS nations(name TEXT PRIMARY KEY,leader TEXT NOT NULL,balance REAL NOT NULL,created_at INTEGER NOT NULL)");
                s.execute("CREATE TABLE IF NOT EXISTS wars(id INTEGER PRIMARY KEY AUTOINCREMENT,attacker TEXT NOT NULL,defender TEXT NOT NULL,started_at INTEGER NOT NULL,active INTEGER NOT NULL DEFAULT 1)");
                s.execute("CREATE TABLE IF NOT EXISTS transactions(id INTEGER PRIMARY KEY AUTOINCREMENT,sender TEXT NOT NULL,receiver TEXT NOT NULL,amount REAL NOT NULL,created_at INTEGER NOT NULL)");
            }
        } catch (Exception e) {
            getLogger().severe("Database initialization failed: " + e.getMessage());
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        for (String name : List.of("nation","money","pay","war","military","caea")) {
            PluginCommand c = getCommand(name);
            if (c != null) { c.setExecutor(this); c.setTabCompleter(this); }
        }
        getLogger().info("CAEA NATIONS 1.0.0 enabled.");
    }

    @Override public void onDisable() {
        try { if (db != null && !db.isClosed()) db.close(); }
        catch (SQLException e) { getLogger().warning("Database close failed: " + e.getMessage()); }
    }

    private void message(CommandSender s, String m) {
        s.sendMessage(ChatColor.translateAlternateColorCodes('&', "&8[&bCAEA&8] &f" + m));
    }
    private String money(double n) { return String.format(Locale.US, "%,.2f%s", n, getConfig().getString("currency-symbol", "$")); }

    private void ensure(Player p) throws SQLException {
        try (PreparedStatement q = db.prepareStatement("INSERT INTO players(uuid,name,balance) VALUES(?,?,?) ON CONFLICT(uuid) DO UPDATE SET name=excluded.name")) {
            q.setString(1,p.getUniqueId().toString()); q.setString(2,p.getName());
            q.setDouble(3,getConfig().getDouble("starting-balance",1000)); q.executeUpdate();
        }
    }
    private double balance(UUID id) throws SQLException {
        try (PreparedStatement q=db.prepareStatement("SELECT balance FROM players WHERE uuid=?")) {
            q.setString(1,id.toString()); try(ResultSet r=q.executeQuery()){ return r.next()?r.getDouble(1):0; }
        }
    }
    private String nation(UUID id) throws SQLException {
        try (PreparedStatement q=db.prepareStatement("SELECT nation FROM players WHERE uuid=?")) {
            q.setString(1,id.toString()); try(ResultSet r=q.executeQuery()){ return r.next()?r.getString(1):null; }
        }
    }
    private boolean nationExists(String n) throws SQLException {
        try(PreparedStatement q=db.prepareStatement("SELECT 1 FROM nations WHERE name=?")) {
            q.setString(1,n); try(ResultSet r=q.executeQuery()){ return r.next(); }
        }
    }
    private boolean isLeader(String n, UUID id) throws SQLException {
        try(PreparedStatement q=db.prepareStatement("SELECT leader FROM nations WHERE name=?")) {
            q.setString(1,n); try(ResultSet r=q.executeQuery()){ return r.next() && r.getString(1).equals(id.toString()); }
        }
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        String root=command.getName().toLowerCase(Locale.ROOT);
        try {
            if(root.equals("caea")) {
                if(!sender.hasPermission("caea.admin")) { message(sender,"&c권한이 없습니다."); return true; }
                if(args.length==1 && args[0].equalsIgnoreCase("reload")) { reloadConfig(); message(sender,"&a설정을 다시 불러왔습니다."); }
                else message(sender,"&e/caea reload");
                return true;
            }
            if(!(sender instanceof Player p)) { message(sender,"&c게임 안에서 실행해 주세요."); return true; }
            ensure(p);
            switch(root) {
                case "money" -> message(p,"보유 자금: &a"+money(balance(p.getUniqueId())));
                case "pay" -> pay(p,args);
                case "nation" -> nationCommand(p,args);
                case "war" -> warCommand(p,args);
                case "military" -> {
                    String n=nation(p.getUniqueId());
                    if(n==null) message(p,"&c소속 국가가 없습니다.");
                    else message(p,"국가: &b"+n+" &7/ 계급: &e시민 (군사 계급 시스템은 확장 예정)");
                }
                default -> message(p,"&c알 수 없는 명령어입니다.");
            }
        } catch(Exception e) {
            getLogger().severe("Command error: "+e.getMessage());
            message(sender,"&c처리 중 오류가 발생했습니다. 관리자에게 문의하세요.");
        }
        return true;
    }

    private void pay(Player p,String[] a) throws SQLException {
        if(a.length!=2) { message(p,"&e/pay <player> <amount>"); return; }
        Player target=Bukkit.getPlayerExact(a[0]);
        if(target==null || target.equals(p)) { message(p,"&c온라인 플레이어를 정확히 입력하세요."); return; }
        double amount;
        try { amount=Double.parseDouble(a[1]); } catch(NumberFormatException e) { message(p,"&c금액은 숫자여야 합니다."); return; }
        if(!Double.isFinite(amount)||amount<=0||amount>1_000_000_000) { message(p,"&c올바른 금액을 입력하세요."); return; }
        ensure(target);
        db.setAutoCommit(false);
        try {
            if(balance(p.getUniqueId())<amount) { db.rollback(); message(p,"&c잔액이 부족합니다."); return; }
            try(PreparedStatement a1=db.prepareStatement("UPDATE players SET balance=balance-? WHERE uuid=?");
                PreparedStatement a2=db.prepareStatement("UPDATE players SET balance=balance+? WHERE uuid=?");
                PreparedStatement log=db.prepareStatement("INSERT INTO transactions(sender,receiver,amount,created_at) VALUES(?,?,?,?)")) {
                a1.setDouble(1,amount); a1.setString(2,p.getUniqueId().toString()); a1.executeUpdate();
                a2.setDouble(1,amount); a2.setString(2,target.getUniqueId().toString()); a2.executeUpdate();
                log.setString(1,p.getUniqueId().toString()); log.setString(2,target.getUniqueId().toString());
                log.setDouble(3,amount); log.setLong(4,System.currentTimeMillis()); log.executeUpdate();
            }
            db.commit(); message(p,"&a"+target.getName()+"님에게 "+money(amount)+" 송금했습니다.");
            message(target,"&a"+p.getName()+"님에게 "+money(amount)+" 받았습니다.");
        } catch(SQLException e) { db.rollback(); throw e; }
        finally { db.setAutoCommit(true); }
    }

    private void nationCommand(Player p,String[] a) throws SQLException {
        if(a.length==0) { message(p,"&e/nation <create|info|list|join|leave>"); return; }
        switch(a[0].toLowerCase(Locale.ROOT)) {
            case "create" -> {
                if(a.length!=2) { message(p,"&e/nation create <name>"); return; }
                String n=a[1]; int max=getConfig().getInt("max-nation-name-length",16);
                if(!n.matches("[가-힣a-zA-Z0-9_]{2,"+max+"}")) { message(p,"&c국가명은 2~"+max+"자의 한글/영문/숫자만 가능합니다."); return; }
                if(nation(p.getUniqueId())!=null) { message(p,"&c이미 국가에 가입되어 있습니다."); return; }
                if(nationExists(n)) { message(p,"&c이미 존재하는 국가입니다."); return; }
                double cost=getConfig().getDouble("nation-create-cost",5000);
                if(balance(p.getUniqueId())<cost) { message(p,"&c국가 설립 비용이 부족합니다: "+money(cost)); return; }
                db.setAutoCommit(false);
                try(PreparedStatement ins=db.prepareStatement("INSERT INTO nations(name,leader,balance,created_at) VALUES(?,?,?,?)");
                    PreparedStatement upd=db.prepareStatement("UPDATE players SET balance=balance-?,nation=?,rank='대통령' WHERE uuid=?")) {
                    ins.setString(1,n); ins.setString(2,p.getUniqueId().toString()); ins.setDouble(3,getConfig().getDouble("starting-nation-balance",10000)); ins.setLong(4,System.currentTimeMillis()); ins.executeUpdate();
                    upd.setDouble(1,cost); upd.setString(2,n); upd.setString(3,p.getUniqueId().toString()); upd.executeUpdate();
                    db.commit(); message(p,"&a국가 &b"+n+"&a을 설립했습니다.");
                } catch(SQLException e) { db.rollback(); throw e; } finally { db.setAutoCommit(true); }
            }
            case "info" -> {
                String n=a.length>1?a[1]:nation(p.getUniqueId());
                if(n==null) { message(p,"&c국가명을 입력하거나 국가에 가입하세요."); return; }
                try(PreparedStatement q=db.prepareStatement("SELECT leader,balance FROM nations WHERE name=?")) {
                    q.setString(1,n); try(ResultSet r=q.executeQuery()) {
                        if(!r.next()) { message(p,"&c국가를 찾을 수 없습니다."); return; }
                        OfflinePlayer leader=Bukkit.getOfflinePlayer(UUID.fromString(r.getString("leader")));
                        try(PreparedStatement c=db.prepareStatement("SELECT COUNT(*) FROM players WHERE nation=?")) {
                            c.setString(1,n); try(ResultSet cr=c.executeQuery()) {
                                int count=cr.next()?cr.getInt(1):0;
                                message(p,"&b"+n+" &7| 대통령: "+(leader.getName()==null?"Unknown":leader.getName())+" | 인원: "+count+" | 국고: "+money(r.getDouble("balance")));
                            }
                        }
                    }
                }
            }
            case "list" -> {
                List<String> names=new ArrayList<>();
                try(PreparedStatement q=db.prepareStatement("SELECT name FROM nations ORDER BY name"); ResultSet r=q.executeQuery()) { while(r.next()) names.add(r.getString(1)); }
                message(p,names.isEmpty()?"&7등록된 국가가 없습니다.":"&b국가 목록: &f"+String.join(", ",names));
            }
            case "join" -> {
                if(a.length!=2||!nationExists(a[1])) { message(p,"&c/nation join <existing-name>"); return; }
                if(nation(p.getUniqueId())!=null) { message(p,"&c이미 국가에 가입되어 있습니다."); return; }
                try(PreparedStatement q=db.prepareStatement("UPDATE players SET nation=?,rank='시민' WHERE uuid=?")) { q.setString(1,a[1]); q.setString(2,p.getUniqueId().toString()); q.executeUpdate(); }
                message(p,"&a"+a[1]+" 국가에 가입했습니다.");
            }
            case "leave" -> {
                String n=nation(p.getUniqueId());
                if(n==null) { message(p,"&c소속 국가가 없습니다."); return; }
                if(isLeader(n,p.getUniqueId())) { message(p,"&c국가 대표는 먼저 대표 권한을 이전해야 합니다."); return; }
                try(PreparedStatement q=db.prepareStatement("UPDATE players SET nation=NULL,rank='시민' WHERE uuid=?")) { q.setString(1,p.getUniqueId().toString()); q.executeUpdate(); }
                message(p,"&a국가에서 탈퇴했습니다.");
            }
            default -> message(p,"&e/nation <create|info|list|join|leave>");
        }
    }

    private void warCommand(Player p,String[] a) throws SQLException {
        if(a.length==0) { message(p,"&e/war <declare|list|peace>"); return; }
        switch(a[0].toLowerCase(Locale.ROOT)) {
            case "declare" -> {
                if(a.length!=2) { message(p,"&e/war declare <nation>"); return; }
                String own=nation(p.getUniqueId()), enemy=a[1];
                if(own==null||!isLeader(own,p.getUniqueId())) { message(p,"&c국가 대표만 전쟁을 선포할 수 있습니다."); return; }
                if(own.equalsIgnoreCase(enemy)||!nationExists(enemy)) { message(p,"&c상대 국가를 확인하세요."); return; }
                try(PreparedStatement q=db.prepareStatement("INSERT INTO wars(attacker,defender,started_at,active) VALUES(?,?,?,1)")) {
                    q.setString(1,own); q.setString(2,enemy); q.setLong(3,System.currentTimeMillis()); q.executeUpdate();
                    Bukkit.broadcastMessage(ChatColor.translateAlternateColorCodes('&',"&8[&bCAEA&8] &c[전쟁] &f"+own+" 국가가 "+enemy+" 국가에 전쟁을 선포했습니다!"));
                } catch(SQLException e) { message(p,"&c전쟁 등록 실패: 이미 같은 전쟁이 존재할 수 있습니다."); }
            }
            case "list" -> {
                List<String> active=new ArrayList<>();
                try(PreparedStatement q=db.prepareStatement("SELECT attacker,defender FROM wars WHERE active=1"); ResultSet r=q.executeQuery()) { while(r.next()) active.add(r.getString(1)+" VS "+r.getString(2)); }
                message(p,active.isEmpty()?"&7진행 중인 전쟁이 없습니다.":"&c진행 중인 전쟁: &f"+String.join(" | ",active));
            }
            case "peace" -> {
                if(a.length!=2) { message(p,"&e/war peace <nation>"); return; }
                String own=nation(p.getUniqueId());
                if(own==null) { message(p,"&c국가에 가입하세요."); return; }
                if(!isLeader(own,p.getUniqueId())) { message(p,"&c국가 대표만 휴전할 수 있습니다."); return; }
                try(PreparedStatement q=db.prepareStatement("UPDATE wars SET active=0 WHERE active=1 AND ((attacker=? AND defender=?) OR (attacker=? AND defender=?))")) {
                    q.setString(1,own); q.setString(2,a[1]); q.setString(3,a[1]); q.setString(4,own);
                    int changed=q.executeUpdate(); message(p,changed>0?"&a전쟁이 종료되었습니다.":"&c진행 중인 전쟁을 찾을 수 없습니다.");
                }
            }
            default -> message(p,"&e/war <declare|list|peace>");
        }
    }

    @Override public List<String> onTabComplete(CommandSender sender,Command command,String alias,String[] args) {
        if(args.length!=1) return Collections.emptyList();
        List<String> options=switch(command.getName().toLowerCase(Locale.ROOT)) {
            case "nation" -> List.of("create","info","list","join","leave");
            case "war" -> List.of("declare","list","peace");
            case "caea" -> List.of("reload");
            default -> Collections.emptyList();
        };
        String prefix=args[0].toLowerCase(Locale.ROOT);
        return options.stream().filter(x->x.startsWith(prefix)).toList();
    }
}
