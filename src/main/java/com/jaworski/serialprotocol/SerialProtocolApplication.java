package com.jaworski.serialprotocol;

import com.jaworski.serialprotocol.configuration.ChartMapProperties;
import com.jaworski.serialprotocol.configuration.EncChartProperties;
import com.jaworski.serialprotocol.configuration.ShipHullProperties;
import com.jaworski.serialprotocol.configuration.TracksProperties;
import com.jaworski.serialprotocol.nmea.NmeaOutputProperties;
import com.jaworski.serialprotocol.service.StartUp;
import com.jaworski.serialprotocol.udp.server.UdpProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.scheduling.annotation.EnableScheduling;

import javax.imageio.ImageIO;

@EnableScheduling
@SpringBootApplication
@EnableConfigurationProperties({UdpProperties.class, TracksProperties.class, ShipHullProperties.class, ChartMapProperties.class,
        EncChartProperties.class, NmeaOutputProperties.class})
public class SerialProtocolApplication {

    public static void main(String[] args) {
        // Thumbnails read in-memory streams; without this ImageIO spills to a temp file on disk.
        ImageIO.setUseCache(false);
        ConfigurableApplicationContext context = SpringApplication.run(SerialProtocolApplication.class, args);
        StartUp startUp = context.getBean(StartUp.class);
        startUp.start();
    }
}
