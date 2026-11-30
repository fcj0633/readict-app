package com.readict.translation.infrastructure;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.concurrent.Flow;
class LimitedBodyTest {
 @Test void responseByteLimitCancelsSubscription(){
  var body=new QwenTranslationProvider.LimitedBody();var cancelled=new java.util.concurrent.atomic.AtomicBoolean();
  body.onSubscribe(new Flow.Subscription(){public void request(long n){}public void cancel(){cancelled.set(true);}});
  body.onNext(List.of(ByteBuffer.wrap(new byte[65537])));assertThat(cancelled.get()).isTrue();assertThat(body.result).isCompletedExceptionally();
 }
}
