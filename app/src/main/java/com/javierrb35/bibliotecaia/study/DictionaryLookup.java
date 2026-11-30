package com.javierrb35.bibliotecaia.study;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
import org.json.JSONObject;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.Locale;
import java.util.LinkedHashMap;
import java.util.Map;

/** Public Spanish Wiktionary, no credentials, no passage sent. */
final class DictionaryLookup {
    private static final String API = "https://es.wiktionary.org/w/api.php";
    static final String LICENSE = "Wikcionario · CC BY-SA 4.0";
    static final class Entry {
        final String definition, url;
        Entry(String definition, String url) { this.definition=definition; this.url=url; }
    }
    private static final Map<String,Entry> CACHE = new LinkedHashMap<String,Entry>(64,.75f,true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String,DictionaryLookup.Entry> e) { return size()>128; }
    };
    static String word(String selected) {
        if(selected==null) return null;
        String s=selected.trim();
        return WordMeaning.oneWord(s) ? s.toLowerCase(Locale.ROOT) : null;
    }
    static Entry lookup(String selected) throws Exception {
        String word=word(selected);
        if(word==null) return null;
        synchronized(CACHE) { if(CACHE.containsKey(word)) return CACHE.get(word); }
        String encoded=URLEncoder.encode(word,"UTF-8");
        HttpURLConnection c=(HttpURLConnection)new URL(API+"?action=parse&format=json&formatversion=2&redirects=1&prop=text%7Crevid&page="+encoded).openConnection();
        c.setConnectTimeout(5000);
        c.setReadTimeout(5000);
        c.setInstanceFollowRedirects(false);
        c.setRequestProperty("User-Agent","BibliotecaAI Android (https://github.com/JavierRB35/Android_EReader)");
        c.setRequestProperty("Accept","application/json");
        try {
            if(c.getResponseCode()!=200) throw new java.io.IOException("Dictionary HTTP "+c.getResponseCode());
            ByteArrayOutputStream bytes=new ByteArrayOutputStream();
            try(InputStream in=c.getInputStream()) {
                byte[] buf=new byte[4096]; int n;
                while((n=in.read(buf))!=-1) {
                    if(Thread.currentThread().isInterrupted() || bytes.size()+n>1500000) throw new java.io.IOException("Dictionary response interrupted or too large");
                    bytes.write(buf,0,n);
                }
            }
            JSONObject root=new JSONObject(bytes.toString("UTF-8"));
            JSONObject page=root.optJSONObject("parse");
            if(page==null) {
                JSONObject error=root.optJSONObject("error");
                if(error!=null && "missingtitle".equals(error.optString("code"))) return null;
                throw new java.io.IOException("Dictionary unavailable");
            }
            String definition=extractSpanish(page.getString("text"));
            if(definition==null) return null;
            long rev=page.optLong("revid",0);
            String link=rev>0 ? "https://es.wiktionary.org/w/index.php?oldid="+rev : "https://es.wiktionary.org/wiki/"+encoded;
            Entry entry=new Entry(definition,link);
            synchronized(CACHE) { CACHE.put(word,entry); }
            return entry;
        } finally { c.disconnect(); }
    }
    /** Extract only numbered senses within Spanish, never translations/examples. */
    static String extractSpanish(String html) {
        boolean spanish=false;
        StringBuilder result=new StringBuilder();
        int count=0;
        for(Element element:Jsoup.parse(html).select("h2, dt, h3, h4")) {
            String tag=element.tagName();
            if(tag.equals("h2")) {
                if(spanish) break;
                spanish=element.id().equals("Español") || element.selectFirst("[id=Español]")!=null
                    || element.ownText().trim().equals("Español");
                continue;
            }
            if(!spanish) continue;
            if(tag.equals("h3") || tag.equals("h4")) {
                String heading=element.text().toLowerCase(Locale.ROOT);
                if(heading.startsWith("traducciones") || heading.startsWith("referencias")) break;
                continue;
            }
            if(!element.text().trim().matches("[0-9]+")) continue;
            Element dd=element.nextElementSibling();
            if(dd==null || !dd.tagName().equals("dd")) continue;
            Element clean=dd.clone();
            clean.select("ul, ol, dl, table, sup, .mw-editsection").remove();
            String sense=clean.text().trim();
            if(sense.isEmpty()) continue;
            if(result.length()>0) result.append("\n");
            result.append(++count).append(". ").append(sense);
            if(count==3) break;
        }
        return result.length()==0 ? null : result.toString();
    }
}
