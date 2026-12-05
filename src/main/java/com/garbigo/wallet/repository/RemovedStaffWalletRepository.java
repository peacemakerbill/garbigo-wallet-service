package com.garbigo.wallet.repository;

import com.garbigo.wallet.entity.RemovedStaffWallet;
import org.springframework.data.mongodb.repository.MongoRepository;

public interface RemovedStaffWalletRepository extends MongoRepository<RemovedStaffWallet, String> {
}
