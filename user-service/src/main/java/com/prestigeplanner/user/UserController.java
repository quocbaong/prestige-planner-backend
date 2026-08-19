package com.prestigeplanner.user;

import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import java.util.UUID;

@RestController
class UserController {
    private final UserRepository users;
    UserController(UserRepository users){this.users=users;}
    @GetMapping("/internal/users/{id}") UserResponse internal(@PathVariable UUID id){return users.find(id).orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"User not found"));}
    @PutMapping("/api/v1/users/profile") UserResponse update(@org.springframework.security.core.annotation.AuthenticationPrincipal Jwt jwt,@RequestBody UpdateProfileRequest request){UUID id=UUID.fromString(jwt.getClaimAsString("userId"));users.update(id,request);return users.find(id).orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"User not found"));}
}
