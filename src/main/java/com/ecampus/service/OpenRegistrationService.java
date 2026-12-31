package com.ecampus.service;

import java.time.LocalDateTime;
import java.util.List;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.ecampus.model.RegistrationOpenFor;
import com.ecampus.repository.ProgramsRepository;
import com.ecampus.repository.RegistrationOpenForRepository;
import com.ecampus.repository.SchemeDetailsRepository;

@Service
public class OpenRegistrationService {

    private final SchemeDetailsRepository schemeDetailsRepo;
    private final ProgramsRepository programsRepo;
    private final RegistrationOpenForRepository registrationOpenForRepo;

    public OpenRegistrationService(
            SchemeDetailsRepository schemeDetailsRepo,
            ProgramsRepository programsRepo,
            RegistrationOpenForRepository registrationOpenForRepo) {
        this.schemeDetailsRepo = schemeDetailsRepo;
        this.programsRepo = programsRepo;
        this.registrationOpenForRepo = registrationOpenForRepo;
    }

    public List<Object[]> getBatchSpl(List<String> batches, Long termid, String registrationtype) {
        return schemeDetailsRepo.getBchSpl(batches, termid, registrationtype);
    }

    public String getUGPG(Long schemeId) {
        return programsRepo.getUGPGByScheme(schemeId);
    }

    @Transactional
    public void saveRegistrationDate(
            LocalDateTime startDate,
            LocalDateTime endDate,
            Long termid,
            List<Long> bchids,
            String type) {

        if (bchids == null || bchids.isEmpty()) {
            return;
        }
        for (Long bchid : bchids) {
            RegistrationOpenFor rof = registrationOpenForRepo.getRofByTrmBch(termid, bchid, type);
            if (rof != null) {
                rof.setStartdate(startDate);
                rof.setEnddate(endDate);
            } else {
                rof = new RegistrationOpenFor();
                rof.setTermid(termid);
                rof.setBatchid(bchid);
                rof.setRegistrationtype(type);
                rof.setStartdate(startDate);
                rof.setEnddate(endDate);
            }
            registrationOpenForRepo.save(rof);
        }
    }
}