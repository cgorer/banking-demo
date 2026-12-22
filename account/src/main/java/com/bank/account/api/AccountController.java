package com.bank.account.api;

import com.bank.account.domain.Iban;
import com.bank.account.persistence.AccountRepository;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

@RestController
class AccountController {

  private final AccountRepository accounts;

  AccountController(AccountRepository accounts) {
    this.accounts = accounts;
  }

  @GetMapping("/accounts/{iban}")
  ResponseEntity<?> get(@PathVariable Iban iban) {
    var account = accounts.find(iban);
    if (account.isEmpty()) {
      return Problems.response(HttpStatus.NOT_FOUND, "Hesap bulunamadı", "ACCOUNT_NOT_FOUND");
    }
    return ResponseEntity.ok(AccountResponse.of(account.get()));
  }
}
