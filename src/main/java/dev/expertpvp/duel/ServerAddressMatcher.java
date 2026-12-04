package dev.expertpvp.duel;

import java.net.IDN;
import java.util.Locale;

public final class ServerAddressMatcher {
    private ServerAddressMatcher(){ }
    public static String normalizePattern(String raw){
        if(raw==null)throw new IllegalArgumentException("profile_address");
        String value=raw.strip().toLowerCase(Locale.ROOT);
        if(value.equals("*"))return value;
        boolean wildcard=value.startsWith("*.");
        if(wildcard)value=value.substring(2);
        if(value.isEmpty()||value.length()>255||value.contains("/")||value.contains("\\")||value.contains("*")||value.chars().anyMatch(Character::isWhitespace))
            throw new IllegalArgumentException("profile_address");
        int colons=(int)value.chars().filter(c->c==':').count();
        int portAt=value.startsWith("[")?value.indexOf("]:")+1:colons==1?value.indexOf(':'):-1;
        String host=portAt>0?value.substring(0,portAt):value,port=portAt>0?value.substring(portAt):"";
        if(!port.isEmpty()){
            try{int number=Integer.parseInt(port.substring(1));if(number<1||number>65535)throw new NumberFormatException();}
            catch(NumberFormatException ex){throw new IllegalArgumentException("profile_address");}
        }
        if(host.endsWith("."))host=host.substring(0,host.length()-1);
        if(!host.startsWith("[")&&colons<=1)host=IDN.toASCII(host);
        return (wildcard?"*.":"")+host+port;
    }
    private static String host(String address){
        if(address.startsWith("[")){int end=address.indexOf(']');return end>=0?address.substring(0,end+1):address;}
        int at=address.lastIndexOf(':');return at>=0&&address.indexOf(':')==at?address.substring(0,at):address;
    }
    public static int score(String pattern,String address){
        try{
            pattern=normalizePattern(pattern);address=normalizePattern(address);
            if(pattern.equals("*"))return 1;
            if(pattern.equals(address))return 1000+pattern.length();
            boolean wildcard=pattern.startsWith("*.");String plain=wildcard?pattern.substring(2):pattern;
            boolean portSpecific=!plain.equals(host(plain));
            String target=portSpecific?address:host(address);
            if(!wildcard)return plain.equals(target)?500+plain.length():-1;
            return target.endsWith("."+plain)?100+plain.length():-1;
        }catch(IllegalArgumentException ex){return -1;}
    }
}
