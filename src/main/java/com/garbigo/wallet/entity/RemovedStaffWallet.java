package com.garbigo.wallet.entity;

import lombok.Data;
import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * A record of a wallet that belonged to a staff account and was removed by the cleanup job. It keeps what the wallet
 * held at that moment so finance can look into any credit that should not have happened. The wallet itself is gone.
 */
@Data
@Document(collection = "removed_staff_wallets")
public class RemovedStaffWallet {

    @Id
    private String id;

    @Indexed
    private String userId;

    private String accountNumber;

    private String role;

    /** What the wallet held when it was removed. A value above zero means it had been credited. */
    private BigDecimal balanceAtRemoval;

    private String currency;

    private String reason;

    private LocalDateTime walletCreatedAt;

    @CreatedDate
    private LocalDateTime removedAt;
}
