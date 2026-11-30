package com.readict.translation;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import java.nio.charset.StandardCharsets;
import tools.jackson.databind.ObjectMapper;
import com.readict.translation.infrastructure.*;
import com.readict.translation.application.TranslationSourceResolver;
import com.readict.shared.web.ApiProblem;
class QwenTranslationProviderTest {
 final QwenTranslationProvider provider=new QwenTranslationProvider(new TranslationProperties(),new ObjectMapper());
 @Test void timeoutCancelsCompleteResponseFutureWithoutRetry(){
  var c=new TranslationProperties();c.setEnabled(true);c.setApiKey("offline-test-not-a-secret");c.setBaseUrl("https://dashscope.aliyuncs.com/compatible-mode/v1");c.setTotalTimeoutMs(20);
  var future=new java.util.concurrent.CompletableFuture<java.net.http.HttpResponse<byte[]>>();var calls=new java.util.concurrent.atomic.AtomicInteger();
  var fake=new QwenTranslationProvider(c,new ObjectMapper()){
   @Override protected java.util.concurrent.CompletableFuture<java.net.http.HttpResponse<byte[]>> send(java.net.http.HttpRequest request){calls.incrementAndGet();assertThat(request.uri().getPath()).endsWith("/chat/completions");return future;}
  };
  assertThatThrownBy(()->fake.translate("Hello.")).isInstanceOf(ApiProblem.class).extracting("code").isEqualTo("TRANSLATION_TIMEOUT");assertThat(future.isCancelled()).isTrue();assertThat(calls.get()).isEqualTo(1);
 }
 @Test void disabledDoesNotCall(){assertThatThrownBy(()->provider.translate("Hello.")).isInstanceOf(ApiProblem.class).extracting("code").isEqualTo("TRANSLATION_UNAVAILABLE");}
 @Test void validatesEndpoint(){
  assertThat(QwenTranslationProvider.endpoint("https://dashscope.aliyuncs.com/compatible-mode/v1/").getPath()).endsWith("/chat/completions");
  for(String url:new String[]{"http://dashscope.aliyuncs.com/compatible-mode/v1","https://dashscope.aliyuncs.com.evil.test/compatible-mode/v1","https://127.0.0.1/compatible-mode/v1","https://u@dashscope.aliyuncs.com/compatible-mode/v1","https://dashscope.aliyuncs.com/compatible-mode/v1?secret=x"})assertThatThrownBy(()->QwenTranslationProvider.endpoint(url)).isInstanceOf(ApiProblem.class);
 }
 @Test void parsesOnlyCompletedText(){
  var r=provider.parse("{\"model\":\"qwen-mt-flash\",\"choices\":[{\"finish_reason\":\"stop\",\"message\":{\"content\":\"你好\"}}]}".getBytes(StandardCharsets.UTF_8));assertThat(r.text()).isEqualTo("你好");assertThat(r.inputTokens()).isNull();
  for(String response:new String[]{"{}","{\"choices\":[{\"finish_reason\":\"length\",\"message\":{\"content\":\"中\"}}]}","{\"choices\":[{\"finish_reason\":\"stop\",\"message\":{\"content\":\" \"}}]}"})assertThatThrownBy(()->provider.parse(response.getBytes(StandardCharsets.UTF_8))).isInstanceOf(ApiProblem.class);
 }
 @Test void unicodeAndLength(){TranslationSourceResolver.validateText("English 😀",1000);assertThatThrownBy(()->TranslationSourceResolver.validateText("English \ud800",1000)).isInstanceOf(ApiProblem.class);assertThatThrownBy(()->TranslationSourceResolver.validateText("!",1000)).isInstanceOf(ApiProblem.class);assertThatThrownBy(()->TranslationSourceResolver.validateText("a".repeat(1001),1000)).isInstanceOf(ApiProblem.class);}
}
