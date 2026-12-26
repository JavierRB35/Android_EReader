package com.javierrb35.bibliotecaia.reader.speech;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Síntesis de voz Android. Lee el texto por fragmentos cortos (párrafos o frases) y sabe en
 * qué carácter va, para poder pausar, saltar de párrafo, cambiar la velocidad y acompañar la
 * lectura en pantalla. La última locución completada permite encadenar capítulos.
 */
public final class ReaderSpeech {
    public interface Listener {
        void onSpeaking(boolean active);
        void onError(String message);
        default void onAudioActivity(boolean active){}
        default void onFinished(){}
        default void onPaused(boolean paused){}
        /** Empieza a leerse el fragmento [start, end) del texto entregado. */
        default void onSegment(int start,int end){}
        /** Palabra que suena ahora, si el motor de voz lo comunica. */
        default void onWord(int offset){}
    }

    public static final float[] RATES={.8f,1f,1.2f,1.4f,1.7f,2f};
    private static final int SEGMENT=600;
    /** Al ir hacia atrás: más allá de esto se repite el párrafo; antes, se va al anterior. */
    private static final int REPEAT_AFTER=60;

    private final Handler main=new Handler(Looper.getMainLooper());
    private TextToSpeech tts;
    private boolean ready=false,wanted=false,paused=false,completionDelivered=false;
    private int sequence=0;
    private String prefix="";
    private String text="";
    private String language="";
    private List<int[]> segments=new ArrayList<>();
    /** Primer fragmento de la tanda en curso y carácter en el que empezó. */
    private int firstSegment=0,firstOffset=0;
    private int queued=-1;
    private int position=0;
    private float rate=1f;
    private Listener listener;
    private String playingUtterance="";
    private boolean timed;
    private final Runnable timer=()->{timed=false;pause();};

    /** Incluye el breve periodo de inicialización, la pausa y el tránsito entre capítulos. */
    public boolean active(){return wanted;}
    public boolean paused(){return paused;}
    public float rate(){return rate;}

    public void toggle(Context context,String content,int from,String languageTag,Listener callback){
        if(wanted){stop();return;}
        if(content==null||content.trim().isEmpty()){
            callback.onError("No hay texto para escuchar.");
            return;
        }
        listener=callback;
        language=languageTag==null?"":languageTag;
        load(content,from);
        wanted=true;
        paused=false;
        callback.onSpeaking(true);
        if(tts==null){
            tts=new TextToSpeech(context.getApplicationContext(),status->
                main.post(()->initialized(status)));
        }else if(ready){
            chooseVoice();
            speakFrom(position);
        }
    }

    /** Solo se usa al terminar de narrar el capítulo anterior, sin reiniciar la sesión. */
    public void continueWith(String content){
        if(!wanted)return; // El usuario pudo detenerlo mientras se preparaba el siguiente.
        if(content==null||content.trim().isEmpty()){
            stop();
            return;
        }
        load(content,0);
        if(!paused&&ready&&tts!=null)speakFrom(0);
    }

    private void load(String content,int from){
        text=content;
        segments=segments(content,SEGMENT);
        position=Math.max(0,Math.min(from,content.length()));
    }

    private void initialized(int status){
        ready=status==TextToSpeech.SUCCESS;
        if(!ready){
            if(tts!=null){tts.shutdown();tts=null;}
            boolean wasWanted=wanted;
            Listener callback=listener;
            wanted=false;
            paused=false;
            if(wasWanted&&callback!=null){
                callback.onSpeaking(false);
                callback.onError("La síntesis de voz no está disponible en este dispositivo.");
            }
            return;
        }
        if(tts==null)return;
        chooseVoice();
        tts.setOnUtteranceProgressListener(new UtteranceProgressListener(){
            @Override public void onStart(String utteranceId){
                main.post(()->started(utteranceId));
            }
            @Override public void onDone(String utteranceId){
                main.post(()->finished(utteranceId));
            }
            @Override public void onError(String utteranceId){
                main.post(()->failed(utteranceId));
            }
            @Override public void onRangeStart(String utteranceId,int start,int end,int frame){
                main.post(()->word(utteranceId,start));
            }
        });
        if(wanted&&!paused)speakFrom(position);
    }

    /** La lengua del libro si el teléfono tiene voz para ella; si no, español. */
    private void chooseVoice(){
        try{
            if(!language.isEmpty()){
                Locale book=Locale.forLanguageTag(language.replace('_','-'));
                if(!book.getLanguage().isEmpty()&&!book.getLanguage().equals("es")&&
                    tts.isLanguageAvailable(book)>=TextToSpeech.LANG_AVAILABLE){
                    tts.setLanguage(book);
                    return;
                }
            }
            Locale spanish=new Locale("es","ES");
            if(tts.isLanguageAvailable(spanish)>=TextToSpeech.LANG_AVAILABLE)
                tts.setLanguage(spanish);
        }catch(Exception ignored){}
    }

    private void speakFrom(int offset){
        int index=segmentAt(segments,offset);
        if(index<0){reachedEnd();return;}
        int[] segment=segments.get(index);
        sequence++;
        prefix="biblioteca-tts-"+sequence+"-";
        completionDelivered=false;
        firstSegment=index;
        firstOffset=Math.max(segment[0],Math.min(offset,segment[1]-1));
        position=firstOffset;
        queued=index-1;
        tts.setSpeechRate(rate);
        enqueue(index,true);
        enqueue(index+1,false);
    }

    /** Siempre hay un fragmento preparado detrás del que suena: no se oye el cambio. */
    private void enqueue(int index,boolean flush){
        if(!wanted||paused||index!=queued+1||index>=segments.size())return;
        queued=index;
        int[] segment=segments.get(index);
        int from=index==firstSegment?firstOffset:segment[0];
        int result=tts.speak(text.substring(from,segment[1]),
            flush?TextToSpeech.QUEUE_FLUSH:TextToSpeech.QUEUE_ADD,null,prefix+index);
        if(result==TextToSpeech.ERROR)failed(prefix+index);
    }

    private int indexOf(String id){
        if(!wanted||paused||prefix.isEmpty()||!id.startsWith(prefix))return -1;
        try{
            int index=Integer.parseInt(id.substring(prefix.length()));
            return index>=0&&index<segments.size()?index:-1;
        }catch(NumberFormatException e){return -1;}
    }

    private void started(String id){
        int index=indexOf(id);
        if(index<0)return;
        boolean alreadyPlaying=!playingUtterance.isEmpty();
        playingUtterance=id;
        int[] segment=segments.get(index);
        position=index==firstSegment?firstOffset:segment[0];
        if(listener!=null){
            if(!alreadyPlaying)listener.onAudioActivity(true);
            listener.onSegment(segment[0],segment[1]);
            listener.onWord(position);
        }
        enqueue(index+1,false);
    }

    private void word(String id,int start){
        int index=indexOf(id);
        if(index<0||!id.equals(playingUtterance))return;
        position=(index==firstSegment?firstOffset:segments.get(index)[0])+start;
        if(listener!=null)listener.onWord(position);
    }

    private void finished(String id){
        int index=indexOf(id);
        // Entre fragmentos la escucha sigue: solo el último la da por terminada.
        if(index<0||index<segments.size()-1)return;
        silence();
        reachedEnd();
    }

    private void reachedEnd(){
        if(completionDelivered)return;
        completionDelivered=true;
        if(listener!=null)listener.onFinished();
    }

    private void silence(){
        if(playingUtterance.isEmpty())return;
        playingUtterance="";
        if(listener!=null)listener.onAudioActivity(false);
    }

    private void failed(String id){
        if(!wanted||prefix.isEmpty()||!id.startsWith(prefix))return;
        Listener callback=listener;
        stop();
        if(callback!=null)callback.onError("Android no pudo reproducir el texto seleccionado.");
    }

    public void pause(){
        if(!wanted||paused)return;
        paused=true;
        sequence++;
        prefix="";
        if(tts!=null)tts.stop();
        silence();
        main.removeCallbacks(timer);
        timed=false;
        if(listener!=null)listener.onPaused(true);
    }

    public void resume(){
        if(!wanted||!paused)return;
        paused=false;
        if(listener!=null)listener.onPaused(false);
        if(ready&&tts!=null)speakFrom(position);
    }

    /** Un párrafo adelante (1) o atrás (-1); en pausa solo mueve el punto. */
    public void skip(int direction){
        if(!wanted||segments.isEmpty())return;
        int target=skipTarget(segments,position,direction);
        if(target<0)return;
        position=target;
        if(paused){
            int[] segment=segments.get(segmentAt(segments,target));
            if(listener!=null){listener.onSegment(segment[0],segment[1]);listener.onWord(target);}
        }else if(ready&&tts!=null)speakFrom(target);
    }

    public void setRate(float value){
        if(value==rate)return;
        rate=value;
        if(wanted&&!paused&&ready&&tts!=null)speakFrom(position);
    }

    /** Si el apagado automático sigue contando. */
    public boolean timed(){return timed;}
    /** Pausa la voz pasado ese tiempo; 0 lo anula. */
    public void pauseAfter(int minutes){
        main.removeCallbacks(timer);
        timed=minutes>0;
        if(minutes>0)main.postDelayed(timer,minutes*60_000L);
    }

    public void stop(){
        boolean wasWanted=wanted;
        wanted=false;
        paused=false;
        prefix="";
        sequence++;
        silence();
        completionDelivered=false;
        text="";
        segments=new ArrayList<>();
        position=0;
        main.removeCallbacks(timer);
        timed=false;
        if(tts!=null)tts.stop();
        if(wasWanted&&listener!=null)listener.onSpeaking(false);
    }

    public void shutdown(){
        stop();
        if(tts!=null){tts.shutdown();tts=null;}
        ready=false;
    }

    /** Fragmento que contiene ese carácter o el primero que empieza después; -1 si no queda ninguno. */
    static int segmentAt(List<int[]> segments,int offset){
        for(int i=0;i<segments.size();i++)if(offset<segments.get(i)[1])return i;
        return -1;
    }

    static int skipTarget(List<int[]> segments,int position,int direction){
        int index=segmentAt(segments,position);
        if(index<0)index=segments.size()-1;
        if(direction>0)return index+1<segments.size()?segments.get(index+1)[0]:-1;
        if(position-segments.get(index)[0]>REPEAT_AFTER||index==0)return segments.get(index)[0];
        return segments.get(index-1)[0];
    }

    /**
     * Divide el texto en fragmentos [inicio, fin) sin mover un carácter: un párrafo cada uno y,
     * si es largo, por el final de una frase. Las líneas sin letras ni cifras no se leen.
     */
    static List<int[]> segments(String text,int limit){
        List<int[]> out=new ArrayList<>();
        int start=0;
        while(start<text.length()){
            int end=text.indexOf('\n',start);
            if(end<0)end=text.length();
            int from=start;
            while(end-from>limit){
                int cut=sentenceEnd(text,from,from+limit);
                add(out,text,from,cut);
                from=cut;
            }
            add(out,text,from,end);
            start=end+1;
        }
        return out;
    }

    private static int sentenceEnd(String text,int from,int max){
        for(int i=max-1;i>from+(max-from)/3;i--){
            char before=text.charAt(i-1);
            if(text.charAt(i)==' '&&(".!?…»\"".indexOf(before)>=0))return i+1;
        }
        int space=text.lastIndexOf(' ',max-1);
        if(space>from+(max-from)/3)return space+1;
        return Character.isLowSurrogate(text.charAt(max))?max-1:max;
    }

    private static void add(List<int[]> out,String text,int from,int to){
        while(from<to&&Character.isWhitespace(text.charAt(from)))from++;
        while(to>from&&Character.isWhitespace(text.charAt(to-1)))to--;
        for(int i=from;i<to;i++)if(Character.isLetterOrDigit(text.charAt(i))){
            out.add(new int[]{from,to});
            return;
        }
    }
}
