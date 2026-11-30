package com.readict.translation;
import org.junit.jupiter.api.Test;
import static org.mockito.Mockito.*;
import static org.assertj.core.api.Assertions.*;
import java.time.Clock;
import java.util.UUID;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import com.readict.translation.application.*;
import com.readict.translation.infrastructure.*;
import com.readict.translation.infrastructure.persistence.*;
import com.readict.translation.domain.*;
import com.readict.identity.application.RateService;
import com.readict.shared.web.ApiProblem;
class TranslationDisabledTest {
 @Test void disabledFeatureAndMaintenanceDoNotTouchV11TablesOrProvider(){
  var sources=mock(TranslationSourceResolver.class);var db=mock(TranslationRepository.class);var provider=mock(TranslationProvider.class);var rates=mock(RateService.class);
  var service=new TranslationService(sources,provider,new TranslationProperties(),db,new TransactionTemplate(mock(PlatformTransactionManager.class)),rates,Clock.systemUTC());
  assertThatThrownBy(()->service.translate(UUID.randomUUID(),UUID.randomUUID(),null)).isInstanceOf(ApiProblem.class).extracting("code").isEqualTo("TRANSLATION_UNAVAILABLE");
  service.cleanup();verifyNoInteractions(sources,db,provider,rates);
 }
}
