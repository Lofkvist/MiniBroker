package se.lofkvist.minibroker.broker.api;

import java.net.URI;
import java.sql.SQLException;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import se.lofkvist.minibroker.broker.Broker;
import se.lofkvist.minibroker.broker.domain.AccountType;

// Accounts and what arrives into them from outside: bank deposits and securities
// transfers. The account id in the path is trusted; there is no authentication yet.
@RestController
@RequestMapping("/accounts")
class AccountController {

    private final Broker broker;

    AccountController(Broker broker) {
        this.broker = broker;
    }

    record CreateAccountRequest(AccountType type, String label) {
    }

    record AccountCreated(long accountId) {
    }

    // amount is in öre. externalReference is the bank's payment id.
    record DepositRequest(long amount, String externalReference) {
    }

    // cost is the total cost basis in öre. externalReference is Euroclear's transfer id.
    record TransferInRequest(String symbol, long quantity, long cost, String externalReference) {
    }

    record LedgerTransactionCreated(long transactionId) {
    }

    @PostMapping
    ResponseEntity<AccountCreated> create(@RequestBody CreateAccountRequest request) throws SQLException {
        long accountId = broker.createAccount(request.type(), request.label());
        return ResponseEntity.created(URI.create("/accounts/" + accountId)).body(new AccountCreated(accountId));
    }

    @PostMapping("/{accountId}/deposits")
    @ResponseStatus(HttpStatus.CREATED)
    LedgerTransactionCreated deposit(@PathVariable long accountId, @RequestBody DepositRequest request)
            throws SQLException {
        long transactionId = broker.deposit(accountId, request.amount(), request.externalReference());
        return new LedgerTransactionCreated(transactionId);
    }

    @PostMapping("/{accountId}/transfers-in")
    @ResponseStatus(HttpStatus.CREATED)
    LedgerTransactionCreated transferIn(@PathVariable long accountId, @RequestBody TransferInRequest request)
            throws SQLException {
        long transactionId = broker.transferSecuritiesIn(accountId, request.symbol(), request.quantity(),
                request.cost(), request.externalReference());
        return new LedgerTransactionCreated(transactionId);
    }
}
