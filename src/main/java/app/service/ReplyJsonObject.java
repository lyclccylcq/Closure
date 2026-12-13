package app.service;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.StringJoiner;

/** Strict reader for the reply contract's flat object of string fields. */
final class ReplyJsonObject {
    private final String source;
    private int position;

    private ReplyJsonObject(String source){
        this.source=source;
    }

    record Envelope(Map<String,String> fields, String json, String hints) { }

    static Envelope read(String source, boolean allowHints){
        return new ReplyJsonObject(source).readObject(allowHints);
    }

    private Envelope readObject(boolean allowHints){
        String hints=null;
        // Retain the original escaping of the three public fields. Private hints never enter history.
        var retained=new StringJoiner(",", "{", "}");
        Map<String,String> fields=new LinkedHashMap<>();
        expect('{');
        skipWhitespace();
        if(!take('}')){
            do{
                int start=position;
                String key=readString();
                expect(':');
                if(allowHints && key.equals("memoryHints")){
                    if(hints!=null) throw invalid();
                    skipWhitespace();
                    if(source.startsWith("\"",position)) hints=readString();
                    else { skipHintValue(0); hints=""; }
                } else {
                    String value=readString();
                    if(fields.putIfAbsent(key,value)!=null) throw invalid();
                    retained.add(source.substring(start,position));
                }
                skipWhitespace();
                if(take('}')) break;
                expect(',');
            }while(true);
        }
        skipWhitespace();
        if(position!=source.length()) throw invalid();
        return new Envelope(fields,hints==null?source:retained.toString(),hints==null?"":hints);
    }

    // Discard a well-formed but wrongly typed optional field without losing a valid answer.
    private void skipHintValue(int depth){
        if(depth>8)throw invalid();
        skipWhitespace();
        if(source.startsWith("\"",position)){readString();return;}
        boolean object=take('{');
        if(object || take('[')){
            char end=object?'}':']';
            skipWhitespace();
            if(take(end))return;
            do{
                if(object){readString();expect(':');}
                skipHintValue(depth+1);
                skipWhitespace();
                if(take(end))return;
                expect(',');
            }while(true);
        }
        int start=position;
        while(position<source.length() && ",]} \t\r\n".indexOf(source.charAt(position))<0)position++;
        if(!source.substring(start,position).matches("null|true|false|-?(?:0|[1-9][0-9]*)(?:\\.[0-9]+)?(?:[eE][+-]?[0-9]+)?"))
            throw invalid();
    }

    private String readString(){
        expect('"');
        StringBuilder value=new StringBuilder();
        while(position<source.length()){
            char c=source.charAt(position++);
            if(c=='"') return value.toString();
            if(c<0x20) throw invalid();
            if(c!='\\'){
                value.append(c);
                continue;
            }
            if(position==source.length()) throw invalid();
            char escape=source.charAt(position++);
            switch(escape){
                case '"', '\\', '/' -> value.append(escape);
                case 'b' -> value.append('\b');
                case 'f' -> value.append('\f');
                case 'n' -> value.append('\n');
                case 'r' -> value.append('\r');
                case 't' -> value.append('\t');
                case 'u' -> {
                    if(position+4>source.length()) throw invalid();
                    String hex=source.substring(position,position+4);
                    if(!hex.matches("[0-9a-fA-F]{4}")) throw invalid();
                    value.append((char)Integer.parseInt(hex,16));
                    position+=4;
                }
                default -> throw invalid();
            }
        }
        throw invalid();
    }

    private void expect(char value){
        skipWhitespace();
        if(!take(value)) throw invalid();
    }

    private boolean take(char value){
        if(position<source.length() && source.charAt(position)==value){
            position++;
            return true;
        }
        return false;
    }

    private void skipWhitespace(){
        while(position<source.length() && " \t\r\n".indexOf(source.charAt(position))>=0) position++;
    }

    private IllegalArgumentException invalid(){
        return new IllegalArgumentException("模型回复不是完整的 JSON 字符串对象");
    }
}
