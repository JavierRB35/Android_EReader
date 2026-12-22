package com.javierrb35.bibliotecaia.study;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
import org.json.JSONObject;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Public Spanish Wiktionary, no credentials, no passage sent. */
final class DictionaryLookup {
    private static final String API = "https://es.wiktionary.org/w/api.php";
    static final String LICENSE = "Wikcionario · CC BY-SA 4.0";
    private static final int MAX_SENSES=3, MAX_BASES=2, MAX_HOPS=3;
    static final class Entry {
        final String definition, url;
        /** Base word the definition belongs to, or null when it is the selected word's own. */
        final String origin;
        Entry(String definition, String url) { this(definition,url,null); }
        Entry(String definition, String url, String origin) { this.definition=definition; this.url=url; this.origin=origin; }
    }
    /** One numbered sense; base is the word it refers to when it only describes a form of it. */
    static final class Sense {
        final String text, base;
        /** A plain inflection says nothing about meaning; "Diminutivo de casa" still does. */
        final boolean inflection;
        Sense(String text) {
            this.text=text;
            String plain=text.replaceAll("\\([^)]*\\)"," ").replaceAll("\\s+"," ").trim();
            // "Forma del plural de arracimado, participio de arracimar": the nearest base is enough.
            plain=plain.split("[,;.:]",2)[0].trim();
            Matcher form=INFLECTION.matcher(plain), derived=DERIVED.matcher(plain);
            inflection=form.matches();
            base=inflection ? form.group(1).toLowerCase(Locale.ROOT)
                : derived.matches() ? derived.group(1).toLowerCase(Locale.ROOT) : null;
        }
    }
    static final class Page {
        final List<Sense> senses; final String url;
        Page(List<Sense> senses, String url) { this.senses=senses; this.url=url; }
    }
    /** @return null when the dictionary has no Spanish senses for the word. */
    interface Pages { Page get(String word) throws Exception; }

    private static final String TARGET=" (?:de|del verbo) (\\p{L}+)(?: [oy] (?:de )?\\p{L}+)?$";
    private static final Pattern INFLECTION=Pattern.compile(
        "^(?:(?:primera|segunda|tercera) persona|forma (?:del? )?(?:plural|singular|femenin[oa]|masculin[oa])"
        +"|participio|gerundio|infinitivo|plural|femenino|masculino)\\b.*?"+TARGET,
        Pattern.CASE_INSENSITIVE|Pattern.UNICODE_CASE);
    private static final Pattern DERIVED=Pattern.compile(
        "^(?:superlativo|diminutivo|aumentativo|apócope|variante|grafía|forma (?:antigua|anticuada|obsoleta|alternativa))\\b.*?"+TARGET,
        Pattern.CASE_INSENSITIVE|Pattern.UNICODE_CASE);

    private static final Map<String,Page> CACHE = new LinkedHashMap<String,Page>(64,.75f,true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String,Page> e) { return size()>128; }
    };
    static String word(String selected) {
        if(selected==null) return null;
        String s=selected.trim();
        return WordMeaning.oneWord(s) ? s.toLowerCase(Locale.ROOT) : null;
    }
    static Entry lookup(String selected) throws Exception {
        String word=word(selected);
        return word==null ? null : resolve(word,DictionaryLookup::page);
    }
    /**
     * Follow "forma de…" references until a page with an actual meaning. A word
     * with its own meaning and a base ("vino": bebida / venir) shows both. When no
     * base can be read, the literal reference is still better than nothing.
     */
    static Entry resolve(String word,Pages pages) throws Exception {
        Page page=pages.get(word);
        if(page==null || page.senses.isEmpty()) return null;
        StringBuilder text=new StringBuilder(numbered(meanings(page)));
        String url=page.url, origin=null;
        Set<String> seen=new HashSet<>();
        seen.add(word);
        int followed=0;
        for(String base:bases(page)) {
            if(followed==MAX_BASES) break;
            String name=base;
            Page target=null;
            for(int hop=0;hop<MAX_HOPS && name!=null && seen.add(name);hop++) {
                Page next;
                try { next=pages.get(name); }
                catch(Exception unavailable) {
                    if(Thread.currentThread().isInterrupted()) throw unavailable;
                    break;
                }
                if(next==null) break;
                if(!meanings(next).isEmpty()) { target=next; break; }
                Set<String> further=bases(next);
                name=further.isEmpty() ? null : further.iterator().next();
            }
            if(target==null) continue;
            followed++;
            if(text.length()==0) { origin=name; url=target.url; }
            else text.append("\n\nDe ").append(name).append(":\n");
            text.append(numbered(meanings(target)));
        }
        if(text.length()==0) text.append(numbered(page.senses));
        return new Entry(text.toString(),url,origin);
    }
    private static List<Sense> meanings(Page page) {
        List<Sense> own=new ArrayList<>();
        for(Sense sense:page.senses) if(!sense.inflection) own.add(sense);
        return own;
    }
    private static Set<String> bases(Page page) {
        Set<String> result=new LinkedHashSet<>();
        for(Sense sense:page.senses) if(sense.base!=null) result.add(sense.base);
        return result;
    }
    private static String numbered(List<Sense> senses) {
        StringBuilder result=new StringBuilder();
        for(int i=0;i<senses.size() && i<MAX_SENSES;i++) {
            if(i>0) result.append("\n");
            result.append(i+1).append(". ").append(senses.get(i).text);
        }
        return result.toString();
    }
    private static Page page(String word) throws Exception {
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
            List<Sense> senses=senses(page.getString("text"));
            if(senses.isEmpty()) return null;
            long rev=page.optLong("revid",0);
            String link=rev>0 ? "https://es.wiktionary.org/w/index.php?oldid="+rev : "https://es.wiktionary.org/wiki/"+encoded;
            Page entry=new Page(senses,link);
            synchronized(CACHE) { CACHE.put(word,entry); }
            return entry;
        } finally { c.disconnect(); }
    }
    /** Extract only numbered senses within Spanish, never translations/examples. */
    static String extractSpanish(String html) {
        List<Sense> senses=senses(html);
        return senses.isEmpty() ? null : numbered(senses);
    }
    static List<Sense> senses(String html) {
        boolean spanish=false, skipped=false;
        List<Sense> result=new ArrayList<>();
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
                // Other word classes ("Forma verbal") may follow a translation section.
                skipped=heading.startsWith("traducciones") || heading.startsWith("referencias");
                continue;
            }
            if(skipped || !element.text().trim().matches("[0-9]+(?:\\s.*)?")) continue;
            Element dd=element.nextElementSibling();
            if(dd==null || !dd.tagName().equals("dd")) continue;
            Element clean=dd.clone();
            clean.select("ul, ol, dl, table, sup, sub, .mw-editsection").remove();
            String sense=clean.text().trim();
            if(sense.isEmpty()) continue;
            result.add(new Sense(sense));
        }
        return result;
    }
}
