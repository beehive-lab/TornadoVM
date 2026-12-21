// Measurements from beehive-lab/jbang-catalog at f0cecca32098b257448870510f16ae3728b2c4b5.
const measurements = {
  "rtx4090-cuda": {
    "format": 1,
    "tornado": "8.3.1",
    "jdk": "25.0.2",
    "os": "Linux",
    "arch": "amd64",
    "cpuThreads": 32,
    "backend": "CUDA",
    "gpu": "NVIDIA GeForce RTX 4090",
    "results": [
      {
        "workload": "blur",
        "outputs": 786432,
        "checksum": 1485694461,
        "cpuFirstNs": 24975202,
        "gpuFirstNs": 206887122,
        "cpuNs": [
          8141484,
          8049813,
          8098594,
          8079429,
          8097338,
          8050158,
          8035884
        ],
        "gpuNs": [
          412803,
          408393,
          427280,
          427822,
          439972,
          404607,
          399154
        ],
        "kernelNs": 37632,
        "transferNs": 345408
      },
      {
        "workload": "matmul",
        "outputs": 147456,
        "checksum": -808610426,
        "cpuFirstNs": 54250284,
        "gpuFirstNs": 11563548,
        "cpuNs": [
          31425810,
          31419280,
          31423201,
          31428024,
          31414549,
          31405376,
          31325945
        ],
        "gpuNs": [
          197179,
          176572,
          173633,
          190185,
          178551,
          174589,
          170137
        ],
        "kernelNs": 33280,
        "transferNs": 102528
      },
      {
        "workload": "similarity",
        "outputs": 32768,
        "checksum": 1041407109,
        "cpuFirstNs": 18925275,
        "gpuFirstNs": 8595543,
        "cpuNs": [
          4236203,
          4184715,
          4146377,
          4077355,
          4104906,
          4012495,
          3949578
        ],
        "gpuNs": [
          1825587,
          1869433,
          1869403,
          1844284,
          1845631,
          1829698,
          1894001
        ],
        "kernelNs": 73568,
        "transferNs": 1744640
      },
      {
        "workload": "monteCarlo",
        "outputs": 65536,
        "checksum": -1132834421,
        "cpuFirstNs": 20392595,
        "gpuFirstNs": 8316968,
        "cpuNs": [
          11465371,
          11457652,
          11445719,
          11426314,
          11473278,
          11448233,
          11430109
        ],
        "gpuNs": [
          105428,
          114027,
          105334,
          107493,
          103834,
          103432,
          136982
        ],
        "kernelNs": 18272,
        "transferNs": 27104
      }
    ]
  },
  "rtx4090-opencl": {
    "format": 1,
    "tornado": "8.3.1",
    "jdk": "25.0.2",
    "os": "Linux",
    "arch": "amd64",
    "cpuThreads": 32,
    "backend": "OPENCL",
    "gpu": "NVIDIA GeForce RTX 4090",
    "results": [
      {
        "workload": "blur",
        "outputs": 786432,
        "checksum": 1485694461,
        "cpuFirstNs": 45476169,
        "gpuFirstNs": 131715832,
        "cpuNs": [
          8158221,
          8118517,
          8226321,
          8249075,
          8221030,
          8069502,
          8121210
        ],
        "gpuNs": [
          812297,
          882413,
          1052457,
          1165221,
          1522012,
          919187,
          942312
        ],
        "kernelNs": 14336,
        "transferNs": 577824
      },
      {
        "workload": "matmul",
        "outputs": 147456,
        "checksum": -808610426,
        "cpuFirstNs": 57675730,
        "gpuFirstNs": 19566097,
        "cpuNs": [
          31407692,
          33776342,
          33671878,
          33766302,
          33939362,
          33774156,
          33823440
        ],
        "gpuNs": [
          531058,
          512732,
          436556,
          429847,
          458763,
          477865,
          429377
        ],
        "kernelNs": 30976,
        "transferNs": 96352
      },
      {
        "workload": "similarity",
        "outputs": 32768,
        "checksum": 1041407109,
        "cpuFirstNs": 19519956,
        "gpuFirstNs": 6374797,
        "cpuNs": [
          4078621,
          4015659,
          4007870,
          4163200,
          4024780,
          4200743,
          4002478
        ],
        "gpuNs": [
          2292266,
          2362344,
          2532395,
          2336322,
          2350971,
          2395533,
          2340453
        ],
        "kernelNs": 116672,
        "transferNs": 2019104
      },
      {
        "workload": "monteCarlo",
        "outputs": 65536,
        "checksum": -1132834421,
        "cpuFirstNs": 19678298,
        "gpuFirstNs": 15026092,
        "cpuNs": [
          11410535,
          11398667,
          11399953,
          11422240,
          11401613,
          11402361,
          11445133
        ],
        "gpuNs": [
          240058,
          264603,
          207877,
          270007,
          265877,
          293992,
          269534
        ],
        "kernelNs": 11040,
        "transferNs": 24032
      }
    ]
  },
  "uhd770-opencl": {
    "format": 1,
    "tornado": "8.3.1",
    "jdk": "25.0.2",
    "os": "Linux",
    "arch": "amd64",
    "cpuThreads": 32,
    "backend": "OPENCL",
    "gpu": "Intel(R) UHD Graphics 770",
    "results": [
      {
        "workload": "blur",
        "outputs": 786432,
        "checksum": 1485694461,
        "cpuFirstNs": 42973510,
        "gpuFirstNs": 122073071,
        "cpuNs": [
          8323669,
          8294214,
          8308494,
          8331177,
          8355608,
          8380935,
          8355131
        ],
        "gpuNs": [
          2218668,
          1882653,
          2584674,
          2188587,
          2685394,
          1832738,
          2235305
        ],
        "kernelNs": 1112708,
        "transferNs": 182966
      },
      {
        "workload": "matmul",
        "outputs": 147456,
        "checksum": -808610426,
        "cpuFirstNs": 55685297,
        "gpuFirstNs": 12505663,
        "cpuNs": [
          33412614,
          33738117,
          33724125,
          33756784,
          33746380,
          33737059,
          33950579
        ],
        "gpuNs": [
          3512823,
          3433367,
          3359247,
          3615686,
          3410681,
          3375862,
          3333750
        ],
        "kernelNs": 2736718,
        "transferNs": 50428
      },
      {
        "workload": "similarity",
        "outputs": 32768,
        "checksum": 1041407109,
        "cpuFirstNs": 20347731,
        "gpuFirstNs": 11670061,
        "cpuNs": [
          4359904,
          4347850,
          4503023,
          4336328,
          4322097,
          4383789,
          4369120
        ],
        "gpuNs": [
          3412054,
          3435018,
          3348516,
          3344575,
          3255996,
          3336812,
          3297133
        ],
        "kernelNs": 1138437,
        "transferNs": 1201322
      },
      {
        "workload": "monteCarlo",
        "outputs": 65536,
        "checksum": -1132834421,
        "cpuFirstNs": 20388799,
        "gpuFirstNs": 7022274,
        "cpuNs": [
          11439391,
          11441019,
          11493730,
          11533841,
          11483922,
          11464578,
          11397837
        ],
        "gpuNs": [
          913890,
          910320,
          1004501,
          1018329,
          939926,
          911565,
          903396
        ],
        "kernelNs": 475520,
        "transferNs": 17698
      }
    ]
  }
};
