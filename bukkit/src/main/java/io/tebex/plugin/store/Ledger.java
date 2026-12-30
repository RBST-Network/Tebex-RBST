package io.tebex.plugin.store;

import java.sql.*;
import java.util.*;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

/** Single worker per instance. The database mutex serializes writes across backends. */
final class Ledger implements AutoCloseable {
    static final class Row {
        final String kind, id;
        String owner="", parent="";
        long stamp=System.currentTimeMillis();
        final Map<String,String> fields = new TreeMap<>();
        Row(String kind,String id) { this.kind=kind; this.id=id; }
        Row owner(String value) { owner=value; return this; }
        Row parent(String value) { parent=value; return this; }
        Row at(long time) { stamp=time; return this; }
        Row set(String k,Object v) { fields.put(k,String.valueOf(v)); return this; }
        String get(String k) { return fields.getOrDefault(k,""); }
        long number(String k) { try { return Long.parseLong(get(k)); } catch(Exception e) {return 0;} }
        String encode() {
            StringJoiner out=new StringJoiner("\n");
            fields.forEach((k,v)->out.add(k+"="+Base64.getEncoder().encodeToString(v.getBytes(StandardCharsets.UTF_8))));
            return out.toString();
        }
        void decode(String body) {
            for(String line:body.split("\n")) {
                int i=line.indexOf('=');
                if(i>0) set(line.substring(0,i), new String(Base64.getDecoder().decode(line.substring(i+1)),StandardCharsets.UTF_8));
            }
        }
    }
    final String url,user,pass;
    private Connection db;
    Ledger(String url,String user,String pass) { this.url=url; this.user=user; this.pass=pass; }
    void connect() throws Exception {
        if(db!=null && !db.isClosed() && db.isValid(3)) return;
        if(db!=null) db.close();
        boolean embedded=url.startsWith("jdbc:sqlite:");
        if(!embedded && !url.startsWith("jdbc:mariadb:")) throw new IllegalArgumentException("JDBC scheme");
        Class.forName(embedded?"org.sqlite.JDBC":"org.mariadb.jdbc.Driver");
        Connection c=embedded?DriverManager.getConnection(url):DriverManager.getConnection(url,user,pass);
        try(Statement s=c.createStatement()){
            if(embedded) {
                s.execute("PRAGMA busy_timeout=5000");
                s.execute("PRAGMA journal_mode=WAL");
            }
            s.execute("CREATE TABLE IF NOT EXISTS rbst_store (kind VARCHAR(24) NOT NULL, code VARCHAR(150) NOT NULL, account VARCHAR(100) NOT NULL, parent_id VARCHAR(150) NOT NULL, stamp BIGINT NOT NULL, body TEXT NOT NULL, PRIMARY KEY(kind,code)"+
                (embedded?")":", INDEX store_owner(kind,account,stamp), INDEX store_parent(kind,parent_id)) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin"));
            if(embedded) {
                s.execute("CREATE INDEX IF NOT EXISTS store_owner ON rbst_store(kind,account,stamp)");
                s.execute("CREATE INDEX IF NOT EXISTS store_parent ON rbst_store(kind,parent_id)");
            }
            s.execute((embedded?"INSERT OR IGNORE":"INSERT IGNORE")+" INTO rbst_store VALUES ('lock','v1','','',0,'')");
            db=c;
        } catch(Exception e) { c.close(); throw e; }
    }
    interface Work<T> { T run() throws Exception; }
    <T> T write(Work<T> work) throws Exception {
        connect();
        db.setAutoCommit(false);
        try(Statement s=db.createStatement()){
            s.executeUpdate("UPDATE rbst_store SET stamp=stamp+1 WHERE kind='lock' AND code='v1'");
            T v=work.run();
            db.commit();
            return v;
        } catch(Exception e) {db.rollback(); throw e;}
        finally {db.setAutoCommit(true);}
    }
    void save(Row r) throws SQLException {
        if(db.getAutoCommit()) throw new IllegalStateException("Write outside transaction");
        try(PreparedStatement p=db.prepareStatement("REPLACE INTO rbst_store(kind,code,account,parent_id,stamp,body) VALUES(?,?,?,?,?,?)")){
            p.setString(1,r.kind);p.setString(2,r.id);p.setString(3,r.owner);
            p.setString(4,r.parent);p.setLong(5,r.stamp);p.setString(6,r.encode());p.executeUpdate();
        }
    }
    Row one(String kind,String id) throws SQLException {
        List<Row> a=query(kind,"code",id,1,0);return a.isEmpty()?null:a.get(0);
    }
    List<Row> owned(String k,String u) throws SQLException {return query(k,"account",u,0,0);}
    List<Row> children(String k,String ref) throws SQLException {return query(k,"parent_id",ref,0,0);}
    List<Row> all(String k) throws SQLException {return query(k,null,null,0,0);}
    List<Row> query(String k,String field,String value,int limit,int offset) throws SQLException {
        if(field!=null && !Arrays.asList("account","parent_id","code").contains(field)) throw new IllegalArgumentException();
        String sql="SELECT code,account,parent_id,stamp,body FROM rbst_store WHERE kind=?"+
            (field==null?"":" AND "+field+"=?")+" ORDER BY stamp DESC, code"+(limit>0?" LIMIT "+limit+" OFFSET "+offset:"");
        List<Row> rows=new ArrayList<>();
        try(PreparedStatement p=db.prepareStatement(sql)){
            p.setString(1,k);if(field!=null)p.setString(2,value);
            try(ResultSet rs=p.executeQuery()){
                while(rs.next()){
                    Row r=new Row(k,rs.getString(1)).owner(rs.getString(2)).parent(rs.getString(3)).at(rs.getLong(4));
                    r.decode(rs.getString(5));rows.add(r);
                }
            }
        }
        return rows;
    }
    void audit(String actor,String who,String ref,String action,String reason) throws SQLException {
        save(new Row("audit", UUID.randomUUID().toString()).owner(who).parent(ref)
            .set("actor",actor).set("action",action).set("reason",Rules.text(reason)));
    }
    void identity(String uuid,String name) throws SQLException {
        if(uuid.isEmpty() || !name.matches("[.a-zA-Z0-9_ -]{1,32}")) return;
        String lower=name.toLowerCase(Locale.ROOT);
        save(new Row("alias",Rules.key(lower+":"+uuid)).parent(lower).owner(uuid).set("name",name));
        save(new Row("player",uuid).owner(uuid).set("name",name));
    }
    String resolve(String target) throws SQLException {
        String u=Rules.uuid(target);
        if(!u.isEmpty())return u;
        List<Row> matches=children("alias",target.toLowerCase(Locale.ROOT));
        return matches.size()==1?matches.get(0).owner:"";
    }
    @Override public void close() throws SQLException { if(db!=null)db.close(); }
}
