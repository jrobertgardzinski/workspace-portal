package com.jrobertgardzinski.memes.infrastructure;

import com.jrobertgardzinski.memes.application.TagService;
import com.jrobertgardzinski.memes.orchestration.TagMeme;
import com.jrobertgardzinski.memes.tags.Tag;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The tagging boundary: the author curates their meme's tag set (PUT-like replace via POST),
 * everyone reads it. Search rides on the gallery listing ({@code GET /memes?tag=...}).
 */
@RestController
@RequestMapping("/memes/{memeId}/tags")
class TagController {

    record TagsRequest(List<String> tags) {}

    private final TagService tagging;

    TagController(TagService tagging) {
        this.tagging = tagging;
    }

    @PostMapping
    ResponseEntity<?> tag(@PathVariable("memeId") String memeId,
                          @RequestAttribute(RequireSignInFilter.AUTHENTICATED_USER_ID)
                          com.jrobertgardzinski.identity.UserId caller,
                          @RequestBody TagsRequest request) {
        return switch (tagging.tag(memeId, caller, Optional.ofNullable(request.tags()))) {
            case TagMeme.Result.Tagged tagged -> ResponseEntity.ok(Map.of("tags",
                    tagged.tags().stream().map(Tag::value).sorted().toList()));
            case TagMeme.Result.MissingTags missing ->
                    ResponseEntity.badRequest().body(Map.of("status", "TAGS_REQUIRED"));
            case TagMeme.Result.NoSuchMeme noSuchMeme -> ResponseEntity.notFound().build();
            case TagMeme.Result.NotTheAuthor notTheAuthor -> ResponseEntity.status(403).body(Map.of(
                    "status", "NOT_THE_AUTHOR",
                    "detail", "the uploader curates the tags of their own meme"));
            case TagMeme.Result.TooManyTags tooMany ->
                    ResponseEntity.badRequest().body(Map.of("status", "TOO_MANY_TAGS"));
            case TagMeme.Result.InvalidTag invalid -> ResponseEntity.badRequest()
                    .body(Map.of("status", "INVALID_TAG", "detail", invalid.why()));
        };
    }

    @GetMapping
    List<String> tags(@PathVariable("memeId") String memeId) {
        return tagging.tags(memeId).tags().stream().map(Tag::value).sorted().toList();
    }
}
