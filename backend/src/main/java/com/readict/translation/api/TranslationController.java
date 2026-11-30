package com.readict.translation.api;
import java.util.UUID;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.security.core.Authentication;
import com.readict.identity.api.AuthController;
import com.readict.shared.web.ApiProblem;
import com.readict.translation.application.TranslationService;
@RestController
@RequestMapping("/api/v1/translations")
public class TranslationController {
 private final TranslationService service;
 public TranslationController(TranslationService s){service=s;}
 @PostMapping public ResponseEntity<TranslationDtos.Response> translate(Authentication auth,@RequestHeader(value="Idempotency-Key",required=false) String key,@RequestBody(required=false) TranslationDtos.Request body){
   UUID id;try{if(key==null || !key.matches("[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}"))throw new IllegalArgumentException();id=UUID.fromString(key);}catch(RuntimeException e){throw new ApiProblem(400,"INVALID_REQUEST","翻译请求编号无效");}
   return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.translate(AuthController.principal(auth).userId(),id,body));
 }
}
