package app.ui.chat;

import javafx.application.Platform;
import javafx.scene.media.Media;
import javafx.scene.media.MediaPlayer;

import java.net.URL;

public final class SoundPlayer {
    private MediaPlayer currentVoicePlayer;
    private double voiceVolume=0.9;

    public SoundPlayer(){
    }

    public void playVoice(String resourcePath){
        if(resourcePath==null || resourcePath.isBlank()){
            return;
        }

        runOnFxThread(() -> {
            stopVoiceNow();

            URL resourceUrl=SoundPlayer.class.getResource(resourcePath);
            if(resourceUrl==null){
                return;
            }

            Media media=new Media(resourceUrl.toExternalForm());
            currentVoicePlayer=new MediaPlayer(media);
            currentVoicePlayer.setVolume(voiceVolume);
            currentVoicePlayer.setOnEndOfMedia(() -> currentVoicePlayer=null);
            currentVoicePlayer.play();
        });
    }

    public void stopVoice(){
        runOnFxThread(this::stopVoiceNow);
    }

    private void stopVoiceNow(){
        if(currentVoicePlayer!=null){
            currentVoicePlayer.stop();
            currentVoicePlayer.dispose();
            currentVoicePlayer=null;
        }
    }

    void setVoiceVolume(double voiceVolume){
        this.voiceVolume=clampVolume(voiceVolume);
    }

    private void runOnFxThread(Runnable action){
        if(Platform.isFxApplicationThread()){
            action.run();
        }else{
            Platform.runLater(action);
        }
    }

    private double clampVolume(double volume){
        return Math.max(0.0,Math.min(1.0,volume));
    }
}
