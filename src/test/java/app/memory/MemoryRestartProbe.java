package app.memory;
import java.nio.file.Path;
import java.util.List;
public final class MemoryRestartProbe {
    public static void main(String[] args){try(var s=new ConversationStore(Path.of(args[0]))){
        if(args[1].equals("write")){ConversationStoreTest.turn(s,"daily","cross-process","进程重启合成输入","合成回答",List.of());s.draft("daily","重启草稿");s.remember("","回复偏好","简短中文","cross-process",0);}
        else if(!s.session("daily").draft().equals("重启草稿")||s.transcript("daily",true).size()!=1||s.memories("").size()!=1)throw new AssertionError();
        System.out.println("MEMORY_PROCESS_PASS");
    }}
}
