package com.readict.translation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import java.nio.file.*;
import java.util.*;
import tools.jackson.databind.ObjectMapper;
import com.readict.translation.infrastructure.*;
import static org.assertj.core.api.Assertions.*;
@EnabledIfEnvironmentVariable(named="READICT_M07_LIVE_SMOKE",matches="true")
class QwenLiveTest {
 @Test void twoSelfAuthoredInputs() throws Exception {
  var c=new TranslationProperties();c.setEnabled(true);c.setApiKey(System.getenv("DASHSCOPE_API_KEY"));c.setBaseUrl(System.getenv("BAILIAN_BASE_URL"));
  var json=new ObjectMapper();var provider=new QwenTranslationProvider(c,json);var rows=new ArrayList<Map<String,Object>>();
  for(String text:List.of("The small boat reached the quiet harbor before sunset.","before the final bell")){
   long started=System.nanoTime();var result=provider.translate(text);assertThat(result.text()).isNotBlank();
   Map<String,Object> row=new LinkedHashMap<>();row.put("source",text);row.put("text",result.text());row.put("ms",(System.nanoTime()-started)/1000000);row.put("inputTokens",result.inputTokens());row.put("outputTokens",result.outputTokens());rows.add(row);
  }
  Path out=Path.of("../.artifacts/m07/java-smoke.json");Files.createDirectories(out.getParent());Files.writeString(out,json.writeValueAsString(rows));
 }
}
