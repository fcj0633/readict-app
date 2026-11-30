package com.readict.translation.infrastructure;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties("readict.translation")
public class TranslationProperties {
    private boolean enabled=false, persistResults=false;
    private String apiKey="", baseUrl="";
    private int connectTimeoutMs=2000,totalTimeoutMs=5000,maxCodePoints=1000,maxSegments=16,
        perUserHour=60,perUserDayChars=20000,globalDayChars=100000,maxInflight=4,cacheTtlDays=30;
    public boolean isEnabled(){return enabled;} public void setEnabled(boolean v){enabled=v;}
    public boolean isPersistResults(){return persistResults;} public void setPersistResults(boolean v){persistResults=v;}
    public String getApiKey(){return apiKey;} public void setApiKey(String v){apiKey=v;}
    public String getBaseUrl(){return baseUrl;} public void setBaseUrl(String v){baseUrl=v;}
    public int getConnectTimeoutMs(){return connectTimeoutMs;} public void setConnectTimeoutMs(int v){connectTimeoutMs=v;}
    public int getTotalTimeoutMs(){return totalTimeoutMs;} public void setTotalTimeoutMs(int v){totalTimeoutMs=v;}
    public int getMaxCodePoints(){return maxCodePoints;} public void setMaxCodePoints(int v){maxCodePoints=v;}
    public int getMaxSegments(){return maxSegments;} public void setMaxSegments(int v){maxSegments=v;}
    public int getPerUserHour(){return perUserHour;} public void setPerUserHour(int v){perUserHour=v;}
    public int getPerUserDayChars(){return perUserDayChars;} public void setPerUserDayChars(int v){perUserDayChars=v;}
    public int getGlobalDayChars(){return globalDayChars;} public void setGlobalDayChars(int v){globalDayChars=v;}
    public int getMaxInflight(){return maxInflight;} public void setMaxInflight(int v){maxInflight=v;}
    public int getCacheTtlDays(){return cacheTtlDays;} public void setCacheTtlDays(int v){cacheTtlDays=v;}
}
