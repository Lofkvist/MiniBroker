package se.lofkvist.minibroker.broker.api;

import java.net.URI;
import java.sql.SQLException;
import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import se.lofkvist.minibroker.broker.Broker;
import se.lofkvist.minibroker.broker.domain.Account;
import se.lofkvist.minibroker.broker.domain.AccountType;
import se.lofkvist.minibroker.broker.domain.AccountView;

// Accounts, their cash and positions, and what arrives into them from outside: bank
// deposits and securities transfers. SecurityConfiguration lets a request through to an
// account only if the logged-in user owns it.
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

    // amount is in öre. externalReference is the bank's payment id.
    record WithdrawalRequest(long amount, String externalReference) {
    }

    // cost is the total cost basis in öre. externalReference is Euroclear's transfer id.
    record TransferInRequest(String symbol, long quantity, long cost, String externalReference) {
    }

    // externalReference is Euroclear's transfer id.
    record TransferOutRequest(String symbol, long quantity, String externalReference) {
    }

    record LedgerTransactionCreated(long transactionId) {
    }

    // costBasis is the total cost of the held shares in öre. reservedQuantity is held by
    // open SELL orders.
    record PositionResponse(String symbol, long quantity, long reservedQuantity, long costBasis) {
    }

    // Money in öre. spendableCash is cash not reserved by open BUY orders.
    record AccountResponse(long accountId, AccountType type, String label, long cash, long reservedCash,
            long spendableCash, List<PositionResponse> positions) {
    }

    @PostMapping
    ResponseEntity<AccountCreated> create(@RequestBody CreateAccountRequest request, Authentication authentication)
            throws SQLException {
        // The token's subject is the user id; the new account belongs to that user.
        long ownerUserId = Long.parseLong(authentication.getName());
        long accountId = broker.openCustomerAccount(ownerUserId, request.type(), request.label());
        return ResponseEntity.created(URI.create("/accounts/" + accountId)).body(new AccountCreated(accountId));
    }

    @GetMapping("/{accountId}")
    AccountResponse getAccount(@PathVariable long accountId) throws SQLException {
        AccountView view = broker.getAccount(accountId);
        Account account = view.account();
        List<PositionResponse> positions = view.positions().stream()
                .map(position -> new PositionResponse(position.symbol(), position.quantity(),
                        position.reservedQuantity(), position.costBasis()))
                .toList();
        return new AccountResponse(account.accountId(), account.accountType(), account.label(), account.cash(),
                account.reservedCash(), account.spendableCash(), positions);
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

    @PostMapping("/{accountId}/withdrawals")
    @ResponseStatus(HttpStatus.CREATED)
    LedgerTransactionCreated withdraw(@PathVariable long accountId, @RequestBody WithdrawalRequest request)
            throws SQLException {
        long transactionId = broker.withdraw(accountId, request.amount(), request.externalReference());
        return new LedgerTransactionCreated(transactionId);
    }

    @PostMapping("/{accountId}/transfers-out")
    @ResponseStatus(HttpStatus.CREATED)
    LedgerTransactionCreated transferOut(@PathVariable long accountId, @RequestBody TransferOutRequest request)
            throws SQLException {
        long transactionId = broker.transferSecuritiesOut(accountId, request.symbol(), request.quantity(),
                request.externalReference());
        return new LedgerTransactionCreated(transactionId);
    }
}
