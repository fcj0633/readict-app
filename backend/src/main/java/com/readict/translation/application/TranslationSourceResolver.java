package com.readict.translation.application;
import java.util.*;
import java.nio.charset.StandardCharsets;
import org.springframework.stereotype.Component;
import com.readict.translation.api.TranslationDtos.*;
import com.readict.translation.infrastructure.TranslationProperties;
import com.readict.library.infrastructure.persistence.mapper.*;
import com.readict.lexical.application.LookupSourceValidator;
import com.readict.lexical.core.DictionaryJson;
import com.readict.lexical.core.DictionaryProvider;
import com.readict.reading.application.ReadingIndexCache;
import com.readict.shared.web.ApiProblem;
import com.readict.favorites.infrastructure.persistence.FavoriteRepository;
import tools.jackson.databind.JsonNode;
@Component
public class TranslationSourceResolver {
    private final BookMapper books;private final BookArtifactMapper artifacts;private final LookupSourceValidator words;private final ReadingIndexCache indexes;private final TranslationProperties config;
    private final FavoriteRepository favorites;
    private final DictionaryProvider dictionary;
    @org.springframework.beans.factory.annotation.Autowired
    public TranslationSourceResolver(BookMapper b,BookArtifactMapper a,LookupSourceValidator w,ReadingIndexCache i,TranslationProperties c,FavoriteRepository f,DictionaryProvider d){books=b;artifacts=a;words=w;indexes=i;config=c;favorites=f;dictionary=d;}
    public String resolve(UUID user,Request r){
        if(r!=null && "FAVORITE_EXAMPLE".equals(r.kind())) {
            if(!"en".equals(r.sourceLang()) || !"zh-CN".equals(r.targetLang()) || r.bookId()!=null || r.wordSource()!=null || r.passageSource()!=null || r.favoriteSource()==null || r.favoriteSource().favoriteId()==null || r.favoriteSource().exampleId()==null)
                throw new ApiProblem(400,"INVALID_REQUEST","请选择一种翻译来源");
            var row=requireOwned(user,r);
            String existing=FavoriteRepository.text(row,"translation_snapshot");
            if(existing!=null && !existing.isBlank())throw new ApiProblem(409,"FAVORITE_EXAMPLE_ALREADY_TRANSLATED","已有译文，请刷新详情");
            if(!Set.of("sentence","fragment","SENTENCE","FRAGMENT").contains(FavoriteRepository.text(row,"context_kind")))throw invalid();
            String text=FavoriteRepository.text(row,"sentence_snapshot");validateText(text,config.getMaxCodePoints());return text;
        }
        if(r!=null && r.favoriteSource()!=null)throw new ApiProblem(400,"INVALID_REQUEST","请选择一种翻译来源");
        boolean explanation = r != null && "WORD_EXPLANATION".equals(r.kind());
        if(r==null || r.bookId()==null || !"en".equals(r.sourceLang()) || !"zh-CN".equals(r.targetLang()) || !(explanation || "WORD_SENTENCE".equals(r.kind()) || "PASSAGE".equals(r.kind()))) throw new ApiProblem(400,"INVALID_REQUEST","翻译请求格式有误");
        boolean word=explanation || "WORD_SENTENCE".equals(r.kind());
        if(word ? r.wordSource()==null || r.passageSource()!=null : r.passageSource()==null || r.wordSource()!=null) throw new ApiProblem(400,"INVALID_REQUEST","请选择一种翻译来源");
        var book=books.findOwned(r.bookId(),user);if(book==null) throw new ApiProblem(404,"BOOK_NOT_FOUND","书籍不存在");
        if(!"READY".equals(book.getStatus())) throw new ApiProblem(409,"BOOK_NOT_READY","书籍当前不可翻译");
        var artifact=artifacts.selectById(book.getActiveArtifactId());
        if(artifact!=null && "REVOKED".equals(artifact.getStatus())) throw new ApiProblem(409,"ARTIFACT_REVOKED","阅读数据已失效");
        if(artifact==null || !"READY".equals(artifact.getStatus())) throw new ApiProblem(409,"BOOK_NOT_READY","阅读数据未就绪");
        String text;
        if(word) {
            var source = words.validate(artifact, r.wordSource());
            text = source.sentence();
            if (explanation) requireDictionaryMiss(source.surface());
        }
        else {
            var s=r.passageSource();
            if(!artifact.getId().equals(s.artifactId()) || s.spineHref()==null || s.spineHref().isBlank() || s.spineHref().length()>512
                || s.segments()==null || s.segments().isEmpty() || s.segments().size()>config.getMaxSegments() || s.text()==null) throw invalid();
            validateText(s.text(),config.getMaxCodePoints());
            var chapter=indexes.chapter(artifact,s.spineHref());
            List<JsonNode> blocks=new ArrayList<>();chapter.path("blocks").forEach(blocks::add);
            StringBuilder canonical=new StringBuilder();int last=-1;
            for(int i=0;i<s.segments().size();i++) {
                var segment=s.segments().get(i);
                if(segment==null || segment.blockId()==null || segment.blockId().length()>128 || segment.start()==null || segment.end()==null) throw invalid();
                int at=-1;for(int j=0;j<blocks.size();j++) if(segment.blockId().equals(blocks.get(j).path("blockId").asString())){at=j;break;}
                if(at<0 || (i>0 && at!=last+1)) throw invalid();
                var block=blocks.get(at);String value=block.path("text").asString();
                if(value.length()!=block.path("utf16Length").asInt() || !DictionaryJson.digest(value.getBytes(StandardCharsets.UTF_8)).equals(block.path("textHash").asString())) throw new ApiProblem(422,"TEXT_INDEX_MISMATCH","正文索引不匹配，请刷新");
                int start=segment.start(),end=segment.end();
                if(start<0 || end<=start || end>value.length() || (i>0 && start!=0) || (i<s.segments().size()-1 && end!=value.length())) throw invalid();
                boundary(value,start);boundary(value,end);
                if(i>0)canonical.append('\n');canonical.append(value,start,end);last=at;
            }
            text=canonical.toString();if(!text.equals(s.text()))throw invalid();
        }
        validateText(text,config.getMaxCodePoints());return text;
    }
    private void requireDictionaryMiss(String surface) {
        String status;
        try {
            status = dictionary.lookup(surface, null).status();
        } catch (DictionaryJson.DictionaryFailure unavailable) {
            throw new ApiProblem(503, "DICTIONARY_UNAVAILABLE", "词典暂不可用，暂时无法核对该词");
        }
        if (!"NOT_FOUND".equals(status)) {
            throw new ApiProblem(409, "WORD_EXPLANATION_NOT_AVAILABLE", "仅支持解释词典未收录的英文单词，请重新查词");
        }
    }
    public Map<String,Object> requireOwned(UUID user,Request request) {
        var source=request.favoriteSource();
        var row=favorites.ownedExample(user,source.favoriteId(),source.exampleId());
        if(row==null)throw new ApiProblem(404,"FAVORITE_EXAMPLE_NOT_FOUND","收藏例句已不可用");
        return row;
    }
    public static void validateText(String text,int max){
        if(text==null || text.isBlank() || !text.matches("(?s).*[A-Za-z].*"))throw new ApiProblem(422,"TRANSLATION_TEXT_UNSUPPORTED","请选择包含英文的正文");
        if(text.length()>2000 || text.codePointCount(0,text.length())>max)throw new ApiProblem(422,"TRANSLATION_TEXT_TOO_LONG","选区超过翻译长度限制");
        for(int i=0;i<text.length();i++){char c=text.charAt(i);if(Character.isHighSurrogate(c)){if(++i>=text.length() || !Character.isLowSurrogate(text.charAt(i)))throw invalid();}else if(Character.isLowSurrogate(c))throw invalid();}
    }
    private static void boundary(String s,int at){if(at>0 && at<s.length() && Character.isHighSurrogate(s.charAt(at-1)) && Character.isLowSurrogate(s.charAt(at)))throw invalid();}
    private static ApiProblem invalid(){return new ApiProblem(422,"SOURCE_INVALID","所选正文不可验证，请重新选择");}
}
