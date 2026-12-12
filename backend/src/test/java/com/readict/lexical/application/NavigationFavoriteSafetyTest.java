package com.readict.lexical.application;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import com.readict.lexical.api.DictionaryLookupDtos.*;
import com.readict.favorites.application.FavoriteService;
import com.readict.favorites.infrastructure.persistence.FavoriteRepository;
import com.readict.library.infrastructure.persistence.mapper.*;
import com.readict.shared.web.ApiProblem;

class NavigationFavoriteSafetyTest {
    @Test void submittingNavigationSenseCannotCreateFavoriteOrOpenWriteTransaction(){
        Clock clock=Clock.fixed(Instant.parse("2026-12-04T00:00:00Z"),ZoneOffset.UTC);var receipts=new LookupReceiptStore(clock);
        var repo=mock(FavoriteRepository.class);when(repo.receipt(org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.any())).thenReturn(null);var transactions=mock(PlatformTransactionManager.class);var books=mock(BookMapper.class);var artifacts=mock(BookArtifactMapper.class);var sources=mock(LookupSourceValidator.class);
        var service=new FavoriteService(repo,books,artifacts,sources,receipts,clock,new TransactionTemplate(transactions),mock(com.readict.translation.application.TranslationService.class),mock(com.readict.review.application.FavoriteReviewLifecycle.class));
        UUID owner=UUID.randomUUID(),book=UUID.randomUUID(),artifact=UUID.randomUUID();var quote=new Quote("Related test.","","");
        var source=new SourceView(artifact,"a".repeat(64),"epub-safe-v1","chapter.xhtml","b1",0,13,"sentence","Related test.","Related",0,7,"word","sentence",quote);
        var context=new SourceContext(artifact,"chapter.xhtml","b1",0,13,"Related test.","Related",0,7,"word","sentence",quote);
        var dataset=new DatasetView(UUID.randomUUID().toString(),"test","lexical-normalize-v1","local-oald10","oald10-policy-v1");
        // Even if a caller submits a displayed related sense on a mixed response, it has no server draft.
        var receipt=receipts.create(owner,book,source,"FOUND",dataset,List.of("trusted","related"),List.of("trusted-sense","related-sense"),List.of(new LookupReceiptStore.FavoriteDraft("trusted-sense","s0:o0","p0","target","target","SOURCE_HEADWORD",null,"noun","合成释义")));
        var error=assertThrows(ApiProblem.class,()->service.save(new com.readict.identity.domain.ReadictPrincipal(owner, 0, clock.instant()),UUID.randomUUID(),new FavoriteService.SaveRequest(receipt.id(),"related-sense",null,context)));
        assertEquals("INVALID_REQUEST",error.code());verifyNoInteractions(transactions,books,artifacts,sources);verify(repo,never()).insertWord(org.mockito.ArgumentMatchers.<Object[]>any());
        var relatedOnly=receipts.create(owner,book,source,"NOT_FOUND",dataset,List.of("related"),List.of("related-sense"),List.of());
        assertEquals("FAVORITE_WORD_UNAVAILABLE",assertThrows(ApiProblem.class,()->service.save(new com.readict.identity.domain.ReadictPrincipal(owner, 0, clock.instant()),UUID.randomUUID(),new FavoriteService.SaveRequest(relatedOnly.id(),"related-sense",null,context))).code());
    }
}
