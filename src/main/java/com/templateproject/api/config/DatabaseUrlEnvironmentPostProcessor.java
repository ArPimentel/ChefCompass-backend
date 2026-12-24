package com.templateproject.api.config;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.stream.Collectors;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.core.env.*;
public class DatabaseUrlEnvironmentPostProcessor implements EnvironmentPostProcessor {
public void postProcessEnvironment(ConfigurableEnvironment env, SpringApplication app) {
String dbUrl=env.getProperty("DB_URL"); String databaseUrl=env.getProperty("DATABASE_URL");
if ((dbUrl!=null && dbUrl.isBlank()==false) || databaseUrl==null || databaseUrl.isBlank()) return;
URI uri=URI.create(databaseUrl.trim());
String ui=uri.getRawUserInfo()==null?"":uri.getRawUserInfo();
String[] cred=ui.split(":",2);
String q="";
if (uri.getRawQuery()!=null && uri.getRawQuery().isBlank()==false) q=Arrays.stream(uri.getRawQuery().split("&")).filter(p->p.startsWith("channel_binding=")==false).collect(Collectors.joining("&"));
String jdbc="jdbc:postgresql://"+uri.getHost()+(uri.getPort()>0?":"+uri.getPort():"")+uri.getPath()+(q.isEmpty()?"?sslmode=require":"?"+q);
Map<String,Object> props=new HashMap<>();
props.put("spring.datasource.url",jdbc);
if (cred.length>0 && cred[0].isEmpty()==false) props.put("spring.datasource.username",decode(cred[0]));
if (cred.length>1) props.put("spring.datasource.password",decode(cred[1]));
env.getPropertySources().addFirst(new MapPropertySource("databaseUrl",props));
}
private String decode(String v){return URLDecoder.decode(v.replace("+","%2B"),StandardCharsets.UTF_8);}
}
