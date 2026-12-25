package com.readict.translation;
import static org.mockito.Mockito.*;
import static org.assertj.core.api.Assertions.*;
import org.junit.jupiter.api.*;
import java.util.*;
import java.nio.charset.StandardCharsets;
import com.readict.translation.application.TranslationSourceResolver;
import com.readict.translation.api.TranslationDtos.*;
import com.readict.translation.infrastructure.TranslationProperties;
import com.readict.library.infrastructure.persistence.mapper.*;
import com.readict.library.infrastructure.persistence.entity.*;
import com.readict.lexical.application.LookupSourceValidator;
import com.readict.lexical.core.DictionaryJson;
import com.readict.reading.application.ReadingIndexCache;
import com.readict.shared.web.ApiProblem;
class TranslationSourceResolverTest {
 final UUID user=UUID.randomUUID(),bookId=UUID.randomUUID(),artifactId=UUID.randomUUID();
 final BookMapper books=mock(BookMapper.class);final BookArtifactMapper artifacts=mock(BookArtifactMapper.class);final ReadingIndexCache indexes=mock(ReadingIndexCache.class);
 final TranslationSourceResolver resolver=new TranslationSourceResolver(books,artifacts,mock(LookupSourceValidator.class),indexes,new TranslationProperties(),
         mock(com.readict.favorites.infrastructure.persistence.FavoriteRepository.class),
         mock(com.readict.lexical.core.DictionaryProvider.class));
 @BeforeEach void setup(){
  var book=mock(BookEntity.class);when(book.getStatus()).thenReturn("READY");when(book.getActiveArtifactId()).thenReturn(artifactId);when(books.findOwned(bookId,user)).thenReturn(book);
  var artifact=mock(BookArtifactEntity.class);when(artifact.getId()).thenReturn(artifactId);when(artifact.getStatus()).thenReturn("READY");when(artifacts.selectById(artifactId)).thenReturn(artifact);
  var list=new ArrayList<Map<String,Object>>();int i=0;for(String text:List.of("First 😀 block.","Second block.","Third.")){list.add(Map.of("blockId","b"+(i++),"text",text,"utf16Length",text.length(),"textHash",DictionaryJson.digest(text.getBytes(StandardCharsets.UTF_8))));}
  when(indexes.chapter(artifact,"chapter.xhtml")).thenReturn(DictionaryJson.parse(DictionaryJson.json(Map.of("blocks",list))));
 }
 Request request(String text,Segment... segments){return new Request("PASSAGE",bookId,"en","zh-CN",null,new PassageSource(artifactId,"chapter.xhtml",List.of(segments),text));}
 @Test void rebuildsAcrossConsecutiveBlocks(){assertThat(resolver.resolve(user,request("block.\nSecond",new Segment("b0",9,15),new Segment("b1",0,6)))).isEqualTo("block.\nSecond");}
 @Test void rejectsSurrogateSplitAndForgery(){
  assertThatThrownBy(()->resolver.resolve(user,request("First",new Segment("b0",0,7)))).isInstanceOf(ApiProblem.class);
  assertThatThrownBy(()->resolver.resolve(user,request("forged",new Segment("b1",0,6)))).isInstanceOf(ApiProblem.class);
 }
 @Test void rejectsGapsAndPartialIntermediateBoundaries(){
  assertThatThrownBy(()->resolver.resolve(user,request("block.\nThird.",new Segment("b0",9,15),new Segment("b2",0,6)))).isInstanceOf(ApiProblem.class);
  assertThatThrownBy(()->resolver.resolve(user,request("First\nSecond",new Segment("b0",0,5),new Segment("b1",0,6)))).isInstanceOf(ApiProblem.class);
 }
 @Test void preservesStorageUnavailable(){when(indexes.chapter(any(),any())).thenThrow(new ApiProblem(503,"STORAGE_UNAVAILABLE","unavailable"));assertThatThrownBy(()->resolver.resolve(user,request("Second",new Segment("b1",0,6)))).isInstanceOf(ApiProblem.class).extracting("status").isEqualTo(503);}
}
